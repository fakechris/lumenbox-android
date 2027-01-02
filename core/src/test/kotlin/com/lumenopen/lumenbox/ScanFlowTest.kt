package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.auth.OAuthExchangeOutcome
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.contract.JoinWaitOffer
import com.lumenopen.lumenbox.pairing.PairingCodeAnswer
import com.lumenopen.lumenbox.pairing.PairingQrDecoder
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import com.lumenopen.lumenbox.pairing.ScanConfirmation
import com.lumenopen.lumenbox.pairing.ScanDoors
import com.lumenopen.lumenbox.pairing.ScanEnd
import com.lumenopen.lumenbox.pairing.ScanFlow
import com.lumenopen.lumenbox.pairing.ScanFlow.Phase
import com.lumenopen.lumenbox.pairing.ScanProblem
import com.lumenopen.lumenbox.relay.X25519Keypair
import com.lumenopen.lumenbox.session.OrganisationPairingError
import java.net.UnknownHostException
import java.util.Base64
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** One scan from the camera to the home screen: which page each code leads to, and how long it names anything. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanFlowTest {
    private val signInCode = read("lumenbox://pair#server=https%3A%2F%2Fbox.example.com%3A8443&code=one")
    private val otherCode = read("lumenbox://pair#server=https%3A%2F%2Fother.example.com&code=two")
    private val address = read("lumenbox://org#server=https%3A%2F%2Fbox.example.com")
    private val macCode = read(macLink())
    private val works = PairingCodeAnswer.Works("Acme Studio", "Lin Xia", 60)

    private fun read(text: String) = PairingQrDecoder.evaluateDecodedText(text)

    private fun macLink(extra: String = ""): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val host = X25519Keypair.fromPrivateSeed(ByteArray(32) { (it + 1).toByte() }).publicKey
        return "lumenbox://pair#hostPub=${encoder.encodeToString(host)}&relay=wss%3A%2F%2Frelay.example.net%2Fv1" +
            "&route=rt_1&pairSecret=${encoder.encodeToString(ByteArray(32) { 7 })}$extra"
    }

    private class Doors : ScanDoors {
        var answer: suspend (QrScanOutcome) -> PairingCodeAnswer = { PairingCodeAnswer.NOT_SAID }
        var signIn: suspend () -> OAuthExchangeOutcome = { authenticated }
        var pair: suspend () -> Boolean = { true }
        val asked = mutableListOf<QrScanOutcome>()
        val spent = mutableListOf<Pair<QrScanOutcome, String?>>()

        override suspend fun describe(offer: QrScanOutcome.OrganisationOffer) = answer(offer.also { asked += it })
        override suspend fun describe(offer: QrScanOutcome.ValidOffer) = answer(offer.also { asked += it })
        override suspend fun signIn(offer: QrScanOutcome.OrganisationOffer): OAuthExchangeOutcome {
            spent += offer to null
            return signIn()
        }
        override suspend fun pair(offer: QrScanOutcome.ValidOffer, macName: String): Boolean {
            spent += offer to macName
            return pair()
        }
    }

    private class World(scope: TestScope) {
        val doors = Doors()
        val ends = mutableListOf<ScanEnd>()
        var begun = 0

        /** How much longer the phone has run than its timers have: it slept. */
        var slept = 0L
        val flow = ScanFlow(doors, scope.backgroundScope, { scope.testScheduler.currentTime + slept }, { begun += 1 }, { ends += it })
        val phase get() = flow.phase.value
        val confirmation get() = (phase as? Phase.Confirming)?.confirmation
        val problem get() = (phase as? Phase.Problem)?.problem
    }

    private companion object {
        val authenticated = OAuthExchangeOutcome.Authenticated(
            connId = "conn_1", deviceId = "dev_1", accessToken = "a", expiresInSeconds = 900, refreshToken = "r",
            scopes = emptyList(), principalName = "Lin Xia",
        )
    }

    @Test
    fun `an organisation's code names whom it signs in, and one confirmation signs in`() = runTest {
        val world = World(this)
        world.doors.answer = { works }
        world.flow.start()
        world.flow.seen(QrScanOutcome.NoQrFound)
        assertEquals(Phase.Scanning, world.phase)
        world.flow.seen(signInCode)
        assertEquals(Phase.Checking, world.phase)
        runCurrent()
        assertEquals(ScanConfirmation.Organisation("box.example.com:8443", "Acme Studio", "Lin Xia"), world.confirmation)
        assertTrue(world.doors.spent.isEmpty())

        world.flow.confirm()
        assertEquals(Phase.Connecting, world.phase)
        world.flow.confirm()
        world.flow.close()
        world.flow.open(otherCode)
        runCurrent()
        assertEquals(Phase.Arrived, world.phase)
        assertEquals(listOf(signInCode to null), world.doors.spent)
        assertEquals(listOf<ScanEnd>(ScanEnd.Success), world.ends)
    }

    @Test
    fun `a Mac's code is confirmed by the Mac's name, and pairs under the name given`() = runTest {
        val world = World(this)
        world.doors.answer = { PairingCodeAnswer.Works("Studio Mac", "Ana", 97) }
        world.flow.open(macCode)
        runCurrent()
        val mac = world.confirmation as ScanConfirmation.Mac
        assertEquals("Studio Mac", mac.name)
        assertEquals("wss://relay.example.net/v1", mac.relay)
        assertTrue(Regex("([0-9A-F]{8} ){7}[0-9A-F]{8}").matches(mac.fingerprint))
        world.flow.confirm("Studio Mac (2)")
        runCurrent()
        assertEquals(Phase.Arrived, world.phase)
        assertEquals(listOf(macCode to "Studio Mac (2)"), world.doors.spent)
    }

    @Test
    fun `the names go with the code's time, and nothing can be confirmed after`() = runTest {
        for (code in listOf(signInCode, macCode)) {
            val world = World(this)
            world.doors.answer = { works }
            world.flow.open(code)
            runCurrent()
            advanceTimeBy(59.seconds)
            runCurrent()
            assertTrue(world.phase is Phase.Confirming)
            advanceTimeBy(1.seconds)
            runCurrent()
            assertEquals(ScanProblem.Expired, world.problem)
            world.flow.confirm()
            runCurrent()
            assertTrue(world.doors.spent.isEmpty())
            assertEquals(listOf<ScanEnd>(ScanEnd.Expired), world.ends)
        }
    }

    @Test
    fun `time the phone slept through counts, and so does the time the question took`() = runTest {
        val world = World(this)
        world.doors.answer = { works }
        world.flow.open(signInCode)
        runCurrent()
        world.slept = 60_000
        world.flow.checkTime()
        assertEquals(ScanProblem.Expired, world.problem)

        // Confirmed in the moment before the app noticed: the code is over, and is not sent.
        val late = World(this)
        late.doors.answer = { works }
        late.flow.open(signInCode)
        runCurrent()
        late.slept = 60_000
        late.flow.confirm()
        runCurrent()
        assertEquals(ScanProblem.Expired, late.problem)
        assertTrue(late.doors.spent.isEmpty())

        val slow = World(this)
        slow.doors.answer = { slow.slept = 61_000; works }
        slow.flow.open(signInCode)
        runCurrent()
        assertEquals(ScanProblem.Expired, slow.problem)
    }

    @Test
    fun `a server that says nothing of its codes names itself, for two minutes at most`() = runTest {
        val world = World(this)
        world.flow.open(signInCode)
        runCurrent()
        assertEquals(ScanConfirmation.Organisation("box.example.com:8443", null, null), world.confirmation)
        advanceTimeBy(119.seconds)
        runCurrent()
        assertTrue(world.phase is Phase.Confirming)
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(ScanProblem.Expired, world.problem)
    }

    @Test
    fun `a code that is over says which way, before and after it is confirmed`() = runTest {
        val ways = listOf(
            PairingCodeAnswer.Expired to ScanProblem.Expired,
            PairingCodeAnswer.Used to ScanProblem.Used,
            PairingCodeAnswer.Unknown to ScanProblem.Unknown,
        )
        val refused = ApiEnvelopeException(400, ApiErrorEnvelope(code = "pairing-code-invalid", error = "-"))
        for (code in listOf(signInCode, macCode)) for ((answer, problem) in ways) {
            val before = World(this)
            before.doors.answer = { answer }
            before.flow.open(code)
            runCurrent()
            assertEquals(problem, before.problem)
            assertTrue(before.doors.spent.isEmpty())

            val after = World(this)
            after.doors.answer = { if (after.doors.asked.size == 1) works else answer }
            after.doors.signIn = { throw refused }
            after.doors.pair = { error("refused") }
            after.flow.open(code)
            runCurrent()
            after.flow.confirm()
            runCurrent()
            assertEquals(problem, after.problem)
            after.flow.scanAgain()
            assertEquals(Phase.Scanning, after.phase)
        }
    }

    @Test
    fun `each other failure has its own page`() = runTest {
        suspend fun after(code: QrScanOutcome, set: Doors.() -> Unit): World {
            val world = World(this)
            world.doors.answer = { works }
            world.doors.set()
            world.flow.open(code)
            runCurrent()
            world.flow.confirm()
            runCurrent()
            return world
        }
        fun refusal(status: Int, code: String) = ApiEnvelopeException(status, ApiErrorEnvelope(code = code, error = "-"))

        assertEquals(
            ScanProblem.Organisation(OrganisationPairingError.AccessRemoved),
            after(signInCode) { signIn = { throw refusal(401, "access-removed") } }.problem,
        )
        assertEquals(
            ScanProblem.Organisation(OrganisationPairingError.TooManyTries),
            after(signInCode) { answer = { throw refusal(429, "sign-in-limited") } }.problem,
        )
        assertEquals(
            ScanProblem.Organisation(OrganisationPairingError.Network),
            after(signInCode) { answer = { throw UnknownHostException() } }.problem,
        )
        // The refusal stands where its server does not say why.
        assertEquals(
            ScanProblem.Organisation(OrganisationPairingError.CodeNotAccepted),
            after(signInCode) { signIn = { throw refusal(400, "pairing-code-invalid") } }.problem,
        )
        assertEquals(ScanProblem.Mac, after(macCode) { answer = { throw UnknownHostException() } }.problem)
        assertEquals(ScanProblem.Mac, after(macCode) { pair = { throw UnknownHostException() } }.problem)
        val waiting = after(signInCode) { signIn = { OAuthExchangeOutcome.AskedToJoin("box.example.com", "Wait for an Admin.") } }
        assertEquals(ScanProblem.WaitingForAdmins("Wait for an Admin."), waiting.problem)
        assertEquals(listOf<ScanEnd>(ScanEnd.NotLetIn), waiting.ends)

        // With something to wait with, the scan gives way to the waiting page, and closing it is not a cancel.
        val waits = after(signInCode) { signIn = { OAuthExchangeOutcome.AskedToJoin("box.example.com", wait = JoinWaitOffer("w", 5)) } }
        assertEquals(ScanFlow.Phase.WaitingForAdmins, waits.flow.phase.value)
        waits.flow.close()
        assertEquals(ScanFlow.Phase.Closed, waits.flow.phase.value)
        assertEquals(listOf<ScanEnd>(ScanEnd.NotLetIn), waits.ends)
    }

    @Test
    fun `an answer that never comes is a failure, not an endless wait`() = runTest {
        val world = World(this)
        world.doors.answer = { withTimeout(5_000) { CompletableDeferred<PairingCodeAnswer>().await() } }
        world.flow.open(macCode)
        advanceTimeBy(6.seconds)
        runCurrent()
        assertEquals(ScanProblem.Mac, world.problem)

        world.doors.answer = { works }
        world.doors.pair = { withTimeout(5_000) { CompletableDeferred<Boolean>().await() } }
        world.flow.open(macCode)
        runCurrent()
        world.flow.confirm()
        advanceTimeBy(6.seconds)
        runCurrent()
        assertEquals(ScanProblem.Mac, world.problem)
    }

    @Test
    fun `codes that are not for this phone each say so`() = runTest {
        val world = World(this)
        for ((text, problem) in listOf(
            "https://example.com/menu" to ScanProblem.NotOurs,
            "lumenbox://pair#nothing" to ScanProblem.NotOurs,
            macLink("&exp=1") to ScanProblem.Expired,
            "lumenbox://pair#server=http%3A%2F%2Fbox.example.com&code=x" to ScanProblem.UnsafeAddress,
            "lumenbox://org#server=https%3A%2F%2F127.0.0.1" to ScanProblem.LocalAddress,
        )) {
            world.flow.start()
            world.flow.seen(read(text))
            assertEquals(problem, world.problem, text)
        }
        world.flow.start()
        world.flow.open(QrScanOutcome.NoQrFound)
        assertEquals(ScanProblem.NothingInPhoto, world.problem)
        assertTrue(world.doors.asked.isEmpty())
    }

    @Test
    fun `an address goes to its sign-in, scanned or typed`() = runTest {
        val world = World(this)
        world.flow.open(address)
        assertEquals(Phase.AtAddress("https://box.example.com"), world.phase)
        world.flow.close()
        assertTrue(world.ends.isEmpty(), "the sign-in goes on")
        world.flow.start()
        world.flow.enter("  ")
        assertEquals(Phase.Scanning, world.phase)
        world.flow.enter(" box.example.com ")
        assertEquals(Phase.AtAddress("box.example.com"), world.phase)
        world.flow.start()
        world.doors.answer = { works }
        world.flow.enter("lumenbox://pair#server=https%3A%2F%2Fbox.example.com%3A8443&code=one")
        runCurrent()
        assertTrue(world.phase is Phase.Confirming)
    }

    @Test
    fun `the second of two codes is the one that stands, whatever the first is doing`() = runTest {
        val world = World(this)
        val first = CompletableDeferred<PairingCodeAnswer>()
        world.doors.answer = { if (it == signInCode) first.await() else PairingCodeAnswer.Works("Other", null, 60) }
        world.flow.open(signInCode)
        runCurrent()
        assertEquals(listOf(signInCode), world.doors.asked)
        world.flow.open(otherCode)
        runCurrent()
        first.complete(PairingCodeAnswer.Expired)
        runCurrent()
        assertEquals("Other", world.confirmation?.name)
        // The first code's time does not run on for the second, and the second's own still does.
        world.flow.confirm()
        runCurrent()
        assertEquals(listOf(otherCode to null), world.doors.spent)
    }

    @Test
    fun `cancelled, nothing is spent and a late answer changes nothing`() = runTest {
        val world = World(this)
        val answer = CompletableDeferred<PairingCodeAnswer>()
        world.doors.answer = { answer.await() }
        world.flow.open(signInCode)
        runCurrent()
        world.flow.close()
        answer.complete(works)
        runCurrent()
        assertEquals(Phase.Closed, world.phase)
        world.flow.confirm()
        runCurrent()
        assertTrue(world.doors.spent.isEmpty())
        assertEquals(listOf<ScanEnd>(ScanEnd.Cancelled), world.ends)
        world.flow.seen(otherCode)
        assertEquals(Phase.Closed, world.phase, "the camera of a closed scanner")
    }

    @Test
    fun `after Keep scanning the code that just failed gets a moment to leave the picture`() = runTest {
        val world = World(this)
        world.doors.answer = { PairingCodeAnswer.Expired }
        for (code in listOf(signInCode, read(macLink()))) {
            world.flow.start()
            world.flow.seen(code)
            runCurrent()
            world.flow.scanAgain()
            world.flow.seen(if (code == signInCode) signInCode else read(macLink()))
            assertEquals(Phase.Scanning, world.phase)
            advanceTimeBy(1_500)
            world.flow.seen(code)
            assertEquals(Phase.Checking, world.phase)
            runCurrent()
        }
    }
}
