package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.auth.OAuthExchangeOutcome
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.RefreshRoundTrip
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import com.lumenopen.lumenbox.security.JcaP256StepUpSigner
import com.lumenopen.lumenbox.session.OrganisationOnboardingState
import com.lumenopen.lumenbox.session.OrganisationPairingError
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The code a signed-in page shows signs the phone in, with no browser (`POST /api/v1/auth/pair`). */
@OptIn(ExperimentalCoroutinesApi::class)
class OrganisationSignInCodeTest {
    private val root = Files.createTempDirectory("lumenbox-sign-in-code").toFile()
    private val vault = InMemoryKeyStoreVault()
    private val store = InstallationStore(vault, File(root, "store"))
    private val requests = mutableListOf<TransportRequest>()
    private var mode = "organisation"
    private var beforeMeta: suspend () -> Unit = {}
    private var pairAnswer: suspend (attempt: Int) -> TransportResponse = { signedIn }
    private val pairs get() = requests.filter { it.path == "/api/v1/auth/pair" }

    private val tokens = tokenManager()
    private val coordinator = coordinator(tokens)

    private fun tokenManager(refresh: RefreshRoundTrip = { _, _ -> error("No refresh") }) =
        OrganisationTokenManager(store, vault, File(root, "locks"), refresh)

    /** What the app makes when it starts: turning the phone mid-sign-in makes a second one beside the first. */
    private fun coordinator(
        tokenManager: OrganisationTokenManager,
        send: suspend (String, TransportRequest, Map<String, String>) -> TransportResponse = { _, _, _ -> error("Nothing sent") },
    ) = OrganisationSessionCoordinator(
        store = store,
        vault = vault,
        oauthClient = PkceOAuthClient(unauthenticatedRoundTrip = { origin, request ->
            assertEquals("https://org.example:8443", origin)
            requests += request
            when (request.path) {
                "/api/v1/meta" -> {
                    beforeMeta()
                    meta()
                }
                "/api/v1/auth/pair" -> pairAnswer(pairs.size)
                else -> error("Signing in with a code asks nothing else: ${request.path}")
            }
        }),
        tokenManager = tokenManager,
        stepUpSigner = JcaP256StepUpSigner.generate("key_stepup_android_1").first,
        authenticatedRoundTrip = send,
    )
    private val offer = QrScanOutcome.OrganisationOffer("https://org.example:8443", "fixture-code")
    private val connectionId = coordinator.deriveOrganisationConnectionId("https://org.example:8443")

    private fun meta() = TransportResponse(
        200, body = """{"api":"1.7","server":"0.5.32","installation":{"mode":"$mode"},"capabilities":[],"preview":[]}""".toByteArray(),
    )

    private val signedIn = signedIn(1, "dev_7")

    private fun signedIn(n: Int, device: String) = TransportResponse(200, body = """
        {"status":"authenticated",
         "tokens":{"deviceId":"$device","tokenType":"Bearer","accessToken":"access-$n","expiresInSeconds":900,
          "accessTokenExpiresAt":"2026-12-31T10:15:00Z","refreshToken":"refresh-$n","refreshTokenExpiresAt":"2027-01-31T10:00:00Z","scopes":["work:read"]},
         "me":{"id":"p_dee","name":"Dee","role":"driver","credential":{"id":"$device","kind":"device","label":"Pixel 9","scopes":["work:read"],
          "createdAt":"2026-12-31T10:00:00Z","expiresAt":"2027-12-31T10:00:00Z"}}}
    """.trimIndent().toByteArray())

    private fun refused(status: Int, code: String) =
        TransportResponse(status, body = """{"code":"$code","error":"The server's own words"}""".toByteArray())

    @AfterEach
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun `a scanned code signs in without a browser or a channel`() = runTest {
        val outcome = coordinator.signInWithCode(offer, deviceName = "P".repeat(80))

        assertTrue(outcome is OAuthExchangeOutcome.Authenticated)
        assertEquals(listOf("/api/v1/meta", "/api/v1/auth/pair"), requests.map { it.path })
        val body = LumenBoxJson.default.parseToJsonElement(pairs.single().body!!.decodeToString()).jsonObject
        assertEquals("fixture-code", body["code"]?.jsonPrimitive?.contentOrNull)
        assertEquals("android", body["platform"]?.jsonPrimitive?.contentOrNull)
        assertEquals("P".repeat(60), body["deviceName"]?.jsonPrimitive?.contentOrNull, "as long as the contract takes")
        assertEquals("key_stepup_android_1", body["stepUpKeyId"]?.jsonPrimitive?.contentOrNull)
        assertNotNull(body["stepUpPublicKey"]?.jsonPrimitive?.contentOrNull)

        val connection = checkNotNull(store.findById(connectionId))
        assertEquals("org.example", connection.displayName)
        assertEquals("https://org.example:8443", connection.serverOriginOrRelayUrl)
        assertEquals("conn_dev_7", connection.connId)
        assertEquals(connectionId, store.activeInstallationId.value)
        assertEquals("access-1", tokens.peekAccessTokenInMemory(connectionId))
        assertEquals("refresh-1", store.readRefreshToken(connectionId))
        assertEquals("key_stepup_android_1", coordinator.registeredStepUpKeyId(connectionId))
        assertEquals(OrganisationOnboardingState.Idle, coordinator.onboardingState.value)
    }

    @Test
    fun `what the server answers about a code is what the person is told, and nothing is stored`() = runTest {
        for ((answer, expected) in listOf(
            refused(400, "pairing-code-invalid") to OrganisationPairingError.CodeNotAccepted, // expired, used or unknown
            refused(401, "access-removed") to OrganisationPairingError.AccessRemoved,
            refused(429, "sign-in-limited") to OrganisationPairingError.TooManyTries,
            refused(503, "something-new") to OrganisationPairingError.Other,
        )) {
            requests.clear()
            pairAnswer = { answer }
            assertTrue(runCatching { coordinator.signInWithCode(offer, "Pixel 9") }.isFailure)
            assertEquals(OrganisationOnboardingState.PairingFailed(expected), coordinator.onboardingState.value)
            assertEquals(1, pairs.size, "a refusal is not asked again")
            assertEquals(emptyList<Any>(), store.listConnections())
        }
        // The next code works.
        pairAnswer = { signedIn }
        coordinator.signInWithCode(offer.copy(code = "next-code"), "Pixel 9")
        assertNotNull(store.findById(connectionId))
    }

    @Test
    fun `an answer lost on the way is asked for again under the same key`() = runTest {
        pairAnswer = { attempt -> if (attempt == 1) throw SocketTimeoutException() else signedIn }
        coordinator.signInWithCode(offer, "Pixel 9")
        assertEquals(2, pairs.size)
        assertEquals(1, pairs.map { checkNotNull(it.idempotencyKey) }.toSet().size)
        assertTrue(pairs.first().readTimeoutMillis * 2 < 30_000, "asked again while the server still repeats the answer")
        assertNotNull(store.findById(connectionId))
    }

    @Test
    fun `the code stays on the phone when the server cannot be reached or is no organisation's`() = runTest {
        for (other in listOf("single-machine", "a-mode-of-later")) {
            mode = other
            assertTrue(runCatching { coordinator.signInWithCode(offer, "Pixel 9") }.isFailure)
            assertEquals(OrganisationOnboardingState.PairingFailed(OrganisationPairingError.Server), coordinator.onboardingState.value)
            assertTrue(pairs.isEmpty(), other)
        }

        for ((failure, expected) in listOf(
            UnknownHostException() to OrganisationPairingError.Network,
            SSLHandshakeException("untrusted") to OrganisationPairingError.Certificate,
        )) {
            val unreachable = OrganisationSessionCoordinator(
                store, vault, PkceOAuthClient(unauthenticatedRoundTrip = { _, request ->
                    assertEquals("/api/v1/meta", request.path)
                    throw failure
                }), tokens,
            )
            assertTrue(runCatching { unreachable.signInWithCode(offer, "Pixel 9") }.isFailure)
            assertEquals(OrganisationOnboardingState.PairingFailed(expected), unreachable.onboardingState.value)
        }
    }

    @Test
    fun `a second code waits for the first, and a browser sign-in begun meanwhile is left alone`() = runTest {
        val sent = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<TransportResponse>()
        pairAnswer = { attempt -> if (attempt == 1) { sent.complete(Unit); answer.await() } else signedIn }
        val first = async { coordinator.signInWithCode(offer, "Pixel 9") }
        sent.await()
        val second = async { coordinator.signInWithCode(offer.copy(code = "next-code"), "Pixel 9") }
        testScheduler.runCurrent()
        assertEquals(1, pairs.size)

        val pending = "a browser sign-in begun after the code was sent".toByteArray()
        vault.write("oauth.pkce.pending", "sessionJson", pending)
        answer.complete(signedIn)
        first.await()
        second.await()
        assertEquals(2, pairs.size)
        assertTrue(pending.contentEquals(vault.read("oauth.pkce.pending", "sessionJson")))
    }

    @Test
    fun `turning the phone and scanning another code ends signed in with the second code alone`() = runTest {
        val sent = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<TransportResponse>()
        pairAnswer = { attempt -> if (attempt == 1) { sent.complete(Unit); answer.await() } else signedIn(2, "dev_8") }
        val firstScreen = async { coordinator.signInWithCode(offer, "Pixel 9") }
        sent.await()

        // The phone is turned: the first screen is gone, the next one has a coordinator and tokens of its own.
        firstScreen.cancel()
        val bearers = mutableListOf<String?>()
        val turned = coordinator(tokenManager(), send = { _, _, headers ->
            bearers += headers["Authorization"]
            TransportResponse(200, body = "{}".toByteArray())
        })
        val second = async { turned.signInWithCode(offer.copy(code = "next-code"), "Pixel 9") }
        testScheduler.runCurrent()
        assertEquals(1, pairs.size, "the second code waits for the first to be answered")
        assertTrue(turned.onboardingState.value is OrganisationOnboardingState.ExchangingCode, "and its screen says it is under way")

        answer.complete(signedIn)
        firstScreen.join()
        second.await()

        assertEquals("conn_dev_8", store.findById(connectionId)?.connId)
        assertEquals("refresh-2", store.readRefreshToken(connectionId))
        turned.transportForOrganisation(connectionId).send(TransportRequest("GET", "/api/v1/inbox"))
        assertEquals(listOf<String?>("Bearer access-2"), bearers)
        assertNull(tokens.peekAccessTokenInMemory(connectionId), "the first sign-in's token is no longer this connection's")
    }

    @Test
    fun `a second code given up while it waits is never sent, and the first still signs in`() = runTest {
        val sent = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<TransportResponse>()
        pairAnswer = { sent.complete(Unit); answer.await() }
        val first = async { coordinator.signInWithCode(offer, "Pixel 9") }
        sent.await()
        val turned = coordinator(tokenManager())
        val second = async { turned.signInWithCode(offer.copy(code = "next-code"), "Pixel 9") }
        testScheduler.runCurrent()
        second.cancel()
        second.join()
        assertEquals(OrganisationOnboardingState.Idle, turned.onboardingState.value)
        answer.complete(signedIn)
        first.await()
        assertEquals(1, pairs.size)
        assertEquals("conn_dev_7", store.findById(connectionId)?.connId)
    }

    @Test
    fun `a sign-in under way is finished when its screen goes away`() = runTest {
        val sent = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<TransportResponse>()
        pairAnswer = { sent.complete(Unit); answer.await() }
        val screen = async { coordinator.signInWithCode(offer, "Pixel 9") }
        sent.await()
        screen.cancel()
        assertFalse(screen.isCompleted)
        answer.complete(signedIn)
        screen.join()
        assertNotNull(store.findById(connectionId), "the code is spent: the tokens it was answered are kept")
        assertEquals(OrganisationOnboardingState.Idle, coordinator.onboardingState.value)
    }

    @Test
    fun `a lookup that ended with its screen leaves no page waiting, and does not end the next one`() = runTest {
        val gates = List(3) { CompletableDeferred<Unit>() }
        var asked = 0
        beforeMeta = { gates[asked++].await() }
        val alone = launch { coordinator.discoverProviders("https://org.example:8443") }
        runCurrent()
        assertTrue(coordinator.onboardingState.value is OrganisationOnboardingState.Discovering)
        alone.cancelAndJoin()
        assertEquals(OrganisationOnboardingState.Idle, coordinator.onboardingState.value)

        val first = launch { coordinator.discoverProviders("https://org.example:8443") }
        runCurrent()
        val next = launch { coordinator.discoverProviders("https://org.example:8443") }
        runCurrent()
        first.cancelAndJoin()
        assertTrue(coordinator.onboardingState.value is OrganisationOnboardingState.Discovering)
        next.cancelAndJoin()
    }
}
