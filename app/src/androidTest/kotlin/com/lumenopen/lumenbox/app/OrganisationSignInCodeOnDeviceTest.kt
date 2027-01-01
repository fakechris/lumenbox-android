package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.ScanScreen
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.pairing.PairingCodeAnswer
import com.lumenopen.lumenbox.pairing.PairingQrDecoder
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import com.lumenopen.lumenbox.pairing.ScanDoors
import com.lumenopen.lumenbox.pairing.ScanFlow
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.TransportResponse
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** An organisation member scans the code their signed-in computer shows: scan, confirm, signed in. */
@RunWith(AndroidJUnit4::class)
class OrganisationSignInCodeOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val files = TemporaryFolder()

    private val codesSent = CopyOnWriteArrayList<String>()

    /** Whether the server says what its codes are, as one from API 1.36 does. */
    @Volatile private var describes = false

    /** Answers `slow` once this is completed. */
    private val slowAnswer = CompletableDeferred<Unit>()

    private val signedInBody = """
        {"status":"authenticated",
         "tokens":{"deviceId":"dev_7","tokenType":"Bearer","accessToken":"access-1","expiresInSeconds":900,
          "accessTokenExpiresAt":"2026-12-31T10:15:00Z","refreshToken":"refresh-1","refreshTokenExpiresAt":"2027-01-31T10:00:00Z","scopes":["work:read"]},
         "me":{"id":"p_dee","name":"Dee","role":"driver","credential":{"id":"dev_7","kind":"device","label":"Test phone","scopes":["work:read"],
          "createdAt":"2026-12-31T10:00:00Z","expiresAt":"2027-12-31T10:00:00Z"}}}
    """.trimIndent()

    /** A server that takes `good` once, and refuses the other codes as the real one does. */
    private suspend fun answer(path: String, body: ByteArray?): TransportResponse = when (path) {
        "/api/v1/meta" ->
            TransportResponse(200, body = """{"api":"1.7","server":"0.5.32","installation":{"mode":"organisation"},"capabilities":[${if (describes) "\"describePairingCode\"" else ""}],"preview":[]}""".encodeToByteArray())
        "/api/v1/auth/pair/describe" ->
            TransportResponse(200, body = """{"status":"ready","installation":{"mode":"organisation","name":"Acme Studio"},"account":{"name":"Dee"},"expiresInSeconds":97}""".encodeToByteArray())
        "/api/v1/auth/pair" -> {
            val code = LumenBoxJson.default.parseToJsonElement(body!!.decodeToString()).jsonObject.getValue("code").jsonPrimitive.content
            codesSent += code
            when (code) {
                "good" -> TransportResponse(200, body = signedInBody.encodeToByteArray())
                "slow" -> {
                    slowAnswer.await()
                    TransportResponse(200, body = signedInBody.replace("dev_7", "dev_6").replace("-1\"", "-0\"").encodeToByteArray())
                }
                "removed" -> TransportResponse(401, body = """{"code":"access-removed","error":"-"}""".encodeToByteArray())
                "limited" -> TransportResponse(429, body = """{"code":"sign-in-limited","error":"-"}""".encodeToByteArray())
                else -> TransportResponse(400, body = """{"code":"pairing-code-invalid","error":"-"}""".encodeToByteArray())
            }
        }
        else -> error("A scanned code opens no browser and asks for no channel: $path")
    }

    private val vault = InMemoryKeyStoreVault()
    private val scope = CoroutineScope(Dispatchers.Main.immediate + Job())
    private lateinit var store: InstallationStore
    private lateinit var flow: ScanFlow

    @Before
    fun startAtTheServer() {
        store = InstallationStore(vault, files.newFolder())
        val coordinator = OrganisationSessionCoordinator(
            store = store,
            vault = vault,
            oauthClient = PkceOAuthClient(unauthenticatedRoundTrip = { _, request -> answer(request.path, request.body) }),
            tokenManager = OrganisationTokenManager(store, vault, files.newFolder(), refreshRoundTrip = { _, _ -> error("No refresh") }),
        )
        flow = ScanFlow(
            object : ScanDoors {
                override suspend fun describe(offer: QrScanOutcome.OrganisationOffer) = coordinator.describeCode(offer)
                override suspend fun signIn(offer: QrScanOutcome.OrganisationOffer) = coordinator.signInWithCode(offer, "Test phone")
                override suspend fun describe(offer: QrScanOutcome.ValidOffer): PairingCodeAnswer = error("No Mac here")
                override suspend fun pair(offer: QrScanOutcome.ValidOffer, macName: String): Boolean = error("No Mac here")
            },
            scope,
            SystemClock::elapsedRealtime,
        )
        show()
    }

    @After
    fun stop() = scope.cancel()

    private fun show() {
        compose.runOnUiThread { compose.activity.setContent { MaterialTheme { ScanScreen(flow, camera = { _, _ -> }) } } }
        compose.waitForIdle()
    }

    private fun words(id: Int, vararg of: Any) = compose.activity.getString(id, *of)

    private fun scanAndConfirm(code: String) {
        val offer = PairingQrDecoder.evaluateDecodedText("lumenbox://pair#server=https%3A%2F%2Forg.example&code=$code")
        compose.runOnUiThread { flow.open(offer) }
        waitForText(words(R.string.scan_sign_in_to, if (describes) "Acme Studio" else "org.example"))
        assertFalse("The code was sent before the person confirmed", code in codesSent)
        compose.onNodeWithTag("scan-confirm").performClick()
    }

    private fun waitForText(text: String) = compose.waitUntil(timeoutMillis = 10_000L) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForArrival() = compose.waitUntil(timeoutMillis = 10_000L) { flow.phase.value == ScanFlow.Phase.Arrived }

    @Test
    fun scanningAndConfirmingOnceSignsIn() {
        for (server in listOf(false, true)) {
            describes = server
            codesSent.clear()
            scanAndConfirm("good")
            waitForArrival()
            assertEquals(listOf("good"), codesSent.toList())
            assertEquals("https://org.example", store.listConnections().single().serverOriginOrRelayUrl)
            compose.runOnUiThread { flow.close() }
        }
    }

    @Test
    fun eachRefusalSaysWhyAndTheNextCodeSignsIn() {
        for ((code, message) in listOf(
            "expired" to R.string.organisation_code_not_accepted, // and a used one: an older server says one thing for both
            "removed" to R.string.organisation_code_access_removed,
            "limited" to R.string.organisation_code_too_many_tries,
        )) {
            scanAndConfirm(code)
            waitForText(words(message))
            compose.onNodeWithText(words(message)).performScrollTo().assertIsDisplayed()
            assertTrue(store.listConnections().isEmpty())
            compose.onNodeWithTag("scan-again").performClick()
        }
        scanAndConfirm("good")
        waitForArrival()
        assertEquals(1, store.listConnections().size)
    }

    @Test
    fun turningThePhoneDoesNotCutOffASignInUnderWay() {
        scanAndConfirm("slow")
        compose.waitUntil(timeoutMillis = 10_000L) { codesSent.toList() == listOf("slow") }

        compose.activityRule.scenario.recreate()
        show() // as the app does: the same scan, on a screen made anew
        compose.onNodeWithText(words(R.string.scan_connecting)).assertIsDisplayed()
        slowAnswer.complete(Unit)

        waitForArrival()
        assertEquals(listOf("slow"), codesSent.toList())
        val connection = store.listConnections().single()
        assertEquals("conn_dev_6", connection.connId)
        assertEquals("refresh-0", store.readRefreshToken(connection.id))
    }
}
