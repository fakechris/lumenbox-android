package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.OrganisationSignInScreen
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.pairing.PairingQrDecoder
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.TransportResponse
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    @Volatile private var signedIn = false
    private lateinit var scan: (QrScanOutcome) -> Unit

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
            TransportResponse(200, body = """{"api":"1.7","server":"0.5.32","installation":{"mode":"organisation"},"capabilities":[],"preview":[]}""".encodeToByteArray())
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

    private fun show(
        confirmedCode: QrScanOutcome.OrganisationOffer? = null,
        store: InstallationStore = InstallationStore(vault, files.newFolder()),
    ): InstallationStore {
        val coordinator = OrganisationSessionCoordinator(
            store = store,
            vault = vault,
            oauthClient = PkceOAuthClient(unauthenticatedRoundTrip = { _, request -> answer(request.path, request.body) }),
            tokenManager = OrganisationTokenManager(store, vault, files.newFolder(), refreshRoundTrip = { _, _ -> error("No refresh") }),
        )
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    val state by coordinator.onboardingState.collectAsState()
                    OrganisationSignInScreen(
                        state = state,
                        coordinator = coordinator,
                        onClose = {},
                        deviceName = "Test phone",
                        initialServerUrl = confirmedCode?.serverUrl,
                        confirmedCode = confirmedCode,
                        onSignedIn = { signedIn = true },
                        scannerCamera = { scan = it },
                    )
                }
            }
        }
        compose.waitForIdle()
        return store
    }

    private fun words(id: Int) = compose.activity.getString(id)

    private fun scanAndConfirm(code: String) {
        val offer = PairingQrDecoder.evaluateDecodedText("lumenbox://pair#server=https%3A%2F%2Forg.example&code=$code")
        compose.runOnIdle { scan(offer) }
        compose.onNodeWithText(words(R.string.organisation_code_confirm_title)).assertIsDisplayed()
        // In the question itself: after a refusal the address is also in the field behind it.
        compose.onNode(hasText("https://org.example") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        assertFalse("The code was sent before the person confirmed", code in codesSent)
        compose.onNodeWithTag("organisation-discovery-continue").performClick()
    }

    private fun waitForText(text: String) = compose.waitUntil(timeoutMillis = 10_000L) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun scanningAndConfirmingOnceSignsIn() {
        val store = show()
        compose.onNodeWithText(words(R.string.organisation_discovery_scan_qr)).performScrollTo().performClick()
        scanAndConfirm("good")
        compose.waitUntil(timeoutMillis = 10_000L) { signedIn }
        assertEquals(listOf("good"), codesSent.toList())
        assertEquals("https://org.example", store.listConnections().single().serverOriginOrRelayUrl)
    }

    @Test
    fun eachRefusalSaysWhyAndTheNextCodeSignsIn() {
        val store = show()
        compose.onNodeWithText(words(R.string.organisation_discovery_scan_qr)).performScrollTo().performClick()
        for ((code, message) in listOf(
            "expired" to R.string.organisation_code_not_accepted, // and a used one: the server says one thing for both
            "removed" to R.string.organisation_code_access_removed,
            "limited" to R.string.organisation_code_too_many_tries,
        )) {
            scanAndConfirm(code)
            waitForText(words(message))
            compose.onNodeWithText(words(message)).performScrollTo().assertIsDisplayed()
            assertFalse(signedIn)
            assertTrue(store.listConnections().isEmpty())
            compose.onNodeWithText(words(R.string.organisation_discovery_scan_again)).performScrollTo().performClick()
        }
        scanAndConfirm("good")
        compose.waitUntil(timeoutMillis = 10_000L) { signedIn }
        assertEquals(1, store.listConnections().size)
    }

    @Test
    fun turningThePhoneAndScanningAnotherCodeKeepsOnlyTheSecondSignIn() {
        val store = show()
        compose.onNodeWithText(words(R.string.organisation_discovery_scan_qr)).performScrollTo().performClick()
        scanAndConfirm("slow")
        compose.waitUntil(timeoutMillis = 10_000L) { codesSent.toList() == listOf("slow") }

        compose.activityRule.scenario.recreate()
        show(store = store) // as the app does: the same installations, a coordinator of its own
        compose.onNodeWithText(words(R.string.organisation_discovery_scan_qr)).performScrollTo().performClick()
        scanAndConfirm("good")
        assertEquals("The second code waits for the first", listOf("slow"), codesSent.toList())
        slowAnswer.complete(Unit)

        compose.waitUntil(timeoutMillis = 10_000L) { signedIn }
        assertEquals(listOf("slow", "good"), codesSent.toList())
        val connection = store.listConnections().single()
        assertEquals("conn_dev_7", connection.connId)
        assertEquals("refresh-1", store.readRefreshToken(connection.id))
    }

    @Test
    fun aCodeConfirmedElsewhereSignsInWithTheScreen() {
        val store = show(QrScanOutcome.OrganisationOffer("https://org.example", "good"))
        compose.waitUntil(timeoutMillis = 10_000L) { signedIn }
        assertEquals(listOf("good"), codesSent.toList())
        assertEquals(1, store.listConnections().size)
    }
}
