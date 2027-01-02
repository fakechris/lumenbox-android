package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.auth.OAuthExchangeOutcome
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import com.lumenopen.lumenbox.session.JoinState
import com.lumenopen.lumenbox.session.JoinWait
import com.lumenopen.lumenbox.session.OrganisationOnboardingState
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.net.UnknownHostException
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A phone that asked to join waits for an Admin, and goes in by itself once one let it. */
@OptIn(ExperimentalCoroutinesApi::class)
class JoinWaitingTest {
    private val root = Files.createTempDirectory("join-waiting").toFile()
    private val vault = InMemoryKeyStoreVault()
    private val store = InstallationStore(vault, File(root, "store"))
    private val offer = QrScanOutcome.OrganisationOffer("https://box.example.com", "code")
    private val server = Server()
    private val phone = coordinator()

    @AfterEach
    fun cleanUp() {
        root.deleteRecursively()
    }

    private class Server {
        var offersWait = true
        var token = "lbxw_1"
        var pair: () -> TransportResponse = { asked() }
        var check: suspend () -> TransportResponse = { asked() }
        val checks = mutableListOf<TransportRequest>()

        fun asked() = answer(
            200,
            """{"status":"asked_to_join","message":"Asked."${if (offersWait) ""","wait":{"token":"$token","checkAgainInSeconds":5}""" else ""}}""",
        )

        suspend fun send(origin: String, request: TransportRequest): TransportResponse {
            assertEquals("https://box.example.com", origin)
            return when (request.path) {
                "/api/v1/meta" -> answer(200, """{"api":"1.37","server":"1","installation":{"mode":"organisation"},"capabilities":[],"preview":[]}""")
                "/api/v1/auth/pair" -> pair()
                "/api/v1/auth/join/check" -> {
                    checks += request
                    check()
                }
                else -> error(request.path)
            }
        }
    }

    private fun coordinator() = OrganisationSessionCoordinator(
        store = store,
        vault = vault,
        oauthClient = PkceOAuthClient(unauthenticatedRoundTrip = server::send),
        tokenManager = OrganisationTokenManager(store, vault, File(root, "locks"), refreshRoundTrip = { _, _ -> error("No refresh") }),
        waitingDeviceName = "Pixel 9",
    )

    private val waiting get() = phone.joining.state.value as JoinState.Waiting

    @Test
    fun `the page that waits signs in once an Admin approves, and asks no more`() = runTest {
        val outcome = phone.signInWithCode(offer, "Pixel 9")
        assertEquals("lbxw_1", (outcome as OAuthExchangeOutcome.AskedToJoin).wait?.token)
        assertEquals("box.example.com", waiting.organisationName)

        val page = launch { phone.joining.whileShown() }
        runCurrent()
        advanceTimeBy(5.seconds)
        runCurrent()
        assertEquals(2, server.checks.size)
        assertFalse(waiting.unreached)
        server.check = { LET_IN }
        advanceTimeBy(5.seconds)
        runCurrent()
        assertTrue(page.isCompleted)

        val connection = store.listConnections().single()
        assertEquals(JoinState.LetIn("box.example.com", connection.id), phone.joining.state.value)
        assertEquals(connection.id, store.activeInstallationId.value, "the only account is the one shown")
        assertEquals("refresh-1", store.readRefreshToken(connection.id))
        val sent = LumenBoxJson.default.parseToJsonElement(server.checks.last().body!!.decodeToString()).jsonObject
        assertEquals(setOf("waitToken", "deviceName", "platform"), sent.keys)
        assertEquals("Pixel 9", sent.getValue("deviceName").jsonPrimitive.content)
        assertEquals(3, server.checks.map { it.idempotencyKey }.toSet().size, "each question under its own key")
        phone.joining.end()
        assertNull(coordinator().joining.state.value, "nothing is left to ask with")
    }

    @Test
    fun `another account in use is not left when the person is let in`() = runTest {
        store.addConnection(InstallationConnection("mac", "c", InstallationConnection.Kind.PERSONAL_MAC, "Mac", "wss://relay.example"))
        phone.signInWithCode(offer, "Pixel 9")
        server.check = { LET_IN }
        phone.joining.check()
        assertEquals("mac", store.activeInstallationId.value)
        assertEquals(2, store.listConnections().size)
        assertTrue(phone.joining.state.value is JoinState.LetIn)
    }

    @Test
    fun `a wait outlives the app`() = runTest {
        phone.signInWithCode(offer, "Pixel 9")
        val later = coordinator()
        assertEquals(phone.joining.state.value, later.joining.state.value)
        server.check = { LET_IN }
        later.joining.check()
        assertTrue(later.joining.state.value is JoinState.LetIn)
        // The screen from before has nothing to ask with any more.
        val asked = server.checks.size
        phone.joining.check()
        assertEquals(asked, server.checks.size)
        assertEquals(later.joining.state.value, phone.joining.state.value)
    }

    /** The screen was rebuilt, as on a rotation, while its question was out. */
    @Test
    fun `an approval the screen before it heard is told on the rebuilt one, until the person has answered`() = runTest {
        store.addConnection(InstallationConnection("mac", "c", InstallationConnection.Kind.PERSONAL_MAC, "Mac", "wss://relay.example"))
        phone.signInWithCode(offer, "Pixel 9")
        val answer = CompletableDeferred<TransportResponse>()
        server.check = { answer.await() }
        val before = launch { phone.joining.check() }
        runCurrent()
        val rebuilt = coordinator()
        val resumed = launch { rebuilt.checkJoiningInBackground() }
        runCurrent()
        answer.complete(LET_IN)
        runCurrent()
        assertTrue(before.isCompleted && resumed.isCompleted)
        val letIn = rebuilt.joining.state.value as JoinState.LetIn
        assertEquals(1, server.checks.size, "its answer is the one there is")
        assertEquals("mac", store.activeInstallationId.value)
        assertEquals(letIn, coordinator().joining.state.value, "asked until it is answered")
        rebuilt.joining.end()
        assertNull(coordinator().joining.state.value)
    }

    @Test
    fun `an approval answered before the rebuilt screen looked is told too, unless the account is gone`() = runTest {
        phone.signInWithCode(offer, "Pixel 9")
        val rebuilt = coordinator()
        server.check = { LET_IN }
        phone.joining.check()
        rebuilt.checkJoiningInBackground()
        val letIn = rebuilt.joining.state.value as JoinState.LetIn
        assertEquals(1, server.checks.size)
        phone.signOutLocally(letIn.connectionId)
        assertNull(coordinator().joining.state.value)
    }

    @Test
    fun `a late approval never takes the place of a sign-in made since`() = runTest {
        phone.signInWithCode(offer, "Pixel 9")
        val answer = CompletableDeferred<TransportResponse>()
        server.check = { answer.await() }
        val check = launch { phone.checkJoiningInBackground() }
        runCurrent()
        server.pair = { LATER_SIGN_IN }
        phone.signInWithCode(offer, "Pixel 9")
        answer.complete(LET_IN)
        runCurrent()
        assertTrue(check.isCompleted)
        val connection = store.listConnections().single()
        assertEquals("conn_dev_8", connection.connId)
        assertEquals("refresh-2", store.readRefreshToken(connection.id))
        assertNull(phone.joining.state.value, "and nobody is asked whether to switch")
        assertNull(coordinator().joining.state.value)
    }

    @Test
    fun `a late approval of an earlier request leaves the newer one waiting`() = runTest {
        phone.signInWithCode(offer, "Pixel 9")
        val answer = CompletableDeferred<TransportResponse>()
        server.check = { answer.await() }
        val check = launch { phone.joining.check() }
        runCurrent()
        server.token = "lbxw_2"
        phone.signInWithCode(offer, "Pixel 9")
        answer.complete(LET_IN)
        runCurrent()
        assertTrue(check.isCompleted)
        assertTrue(store.listConnections().isEmpty())
        assertEquals("lbxw_2", waiting.wait.token)
        server.check = { LET_IN }
        phone.joining.check()
        assertTrue(phone.joining.state.value is JoinState.LetIn)
    }

    @Test
    fun `only the server's own refusal ends a wait`() = runTest {
        phone.signInWithCode(offer, "Pixel 9")
        for (trouble in listOf<suspend () -> TransportResponse>(
            { throw UnknownHostException() },
            { answer(404, "<html>") },
            { answer(503, """{"code":"unavailable","error":"-"}""") },
            { answer(429, """{"code":"sign-in-limited","error":"-"}""") },
        )) {
            server.check = trouble
            phone.joining.check()
            assertTrue(waiting.unreached)
        }
        assertEquals(1, server.checks.map { it.idempotencyKey }.toSet().size, "one question, until it is answered")
        server.check = server::asked
        phone.joining.check()
        assertFalse(waiting.unreached)

        server.check = { answer(400, """{"code":"join-wait-over","error":"-"}""") }
        phone.joining.check()
        assertEquals(JoinState.Over("box.example.com", "https://box.example.com"), phone.joining.state.value)
        assertNull(coordinator().joining.state.value)
        // Asked again: a new wait takes its place.
        phone.signInWithCode(offer, "Pixel 9")
        assertFalse(waiting.unreached)

        // Turned down is an answer of its own.
        server.check = { answer(400, """{"code":"join-declined","error":"-"}""") }
        phone.joining.check()
        assertEquals(JoinState.Over("box.example.com", "https://box.example.com", declined = true), phone.joining.state.value)
        assertNull(coordinator().joining.state.value)
    }

    @Test
    fun `a wait given up asks no more, also while it was being asked`() = runTest {
        phone.signInWithCode(offer, "Pixel 9")
        val answer = CompletableDeferred<TransportResponse>()
        server.check = { answer.await() }
        val page = launch { phone.joining.whileShown() }
        runCurrent()
        phone.joining.end()
        answer.complete(server.asked())
        runCurrent()
        assertNull(phone.joining.state.value)
        assertTrue(page.isCompleted)
        assertNull(coordinator().joining.state.value)
        phone.joining.check()
        assertEquals(1, server.checks.size)
    }

    @Test
    fun `another wait begun while one was asked goes on`() = runTest {
        phone.signInWithCode(offer, "Pixel 9")
        val answer = CompletableDeferred<TransportResponse>()
        server.check = { answer.await() }
        val page = launch { phone.joining.check() }
        runCurrent()
        val other = JoinWait("https://lab.example.com", "lab.example.com", null, "lbxw_2", 5)
        phone.joining.begin(other)
        answer.complete(LET_IN)
        runCurrent()
        assertTrue(page.isCompleted)
        assertEquals(1, store.listConnections().size)
        assertEquals(other, waiting.wait)
        assertEquals(JoinState.Waiting(other), coordinator().joining.state.value)
    }

    @Test
    fun `signed in to the same organisation as somebody else, only the open page takes their place`() = runTest {
        phone.signInWithCode(offer, "Pixel 9")
        val id = phone.deriveOrganisationConnectionId("https://box.example.com")
        store.addConnection(InstallationConnection(id, "conn_old", InstallationConnection.Kind.ORGANISATION, "box", "https://box.example.com"))
        server.check = { LET_IN }
        phone.checkJoiningInBackground()
        assertTrue(server.checks.isEmpty())
        assertEquals("conn_old", store.findById(id)?.connId)
        phone.joining.whileShown()
        assertEquals("conn_dev_7", store.findById(id)?.connId)
    }

    @Test
    fun `an answer on its way is kept when the page goes`() = runTest {
        phone.signInWithCode(offer, "Pixel 9")
        val answer = CompletableDeferred<TransportResponse>()
        server.check = { answer.await() }
        val page = launch { phone.joining.whileShown() }
        runCurrent()
        page.cancel()
        answer.complete(LET_IN)
        runCurrent()
        assertEquals(1, store.listConnections().size)
        assertTrue(phone.joining.state.value is JoinState.LetIn)
    }

    @Test
    fun `a server of before gives nothing to wait with`() = runTest {
        server.offersWait = false
        phone.signInWithCode(offer, "Pixel 9")
        assertNull(phone.joining.state.value)
        assertTrue(phone.onboardingState.value is OrganisationOnboardingState.AskedToJoin)
        phone.joining.check()
        assertTrue(server.checks.isEmpty())
    }

    private companion object {
        fun answer(status: Int, body: String) = TransportResponse(status, body = body.encodeToByteArray())

        val LET_IN = signedIn("dev_7", "1")
        val LATER_SIGN_IN = signedIn("dev_8", "2")

        private fun signedIn(device: String, pair: String) = answer(
            200,
            """
            {"status":"authenticated",
             "tokens":{"deviceId":"$device","tokenType":"Bearer","accessToken":"access-$pair","expiresInSeconds":900,
              "accessTokenExpiresAt":"2026-12-31T10:15:00Z","refreshToken":"refresh-$pair","refreshTokenExpiresAt":"2027-01-31T10:00:00Z","scopes":["work:read"]},
             "me":{"id":"p_dee","name":"Dee","role":"driver","credential":{"id":"$device","kind":"device","label":"Pixel 9","scopes":["work:read"],
              "createdAt":"2026-12-31T10:00:00Z","expiresAt":"2027-12-31T10:00:00Z"}}}
            """.trimIndent(),
        )
    }
}
