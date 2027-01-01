package com.lumenopen.lumenbox.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.widget.Button
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.health.HealthApplication
import com.lumenopen.lumenbox.relay.X25519Keypair
import java.io.File
import java.util.Base64
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExternalOrganisationLinkOnDeviceTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val discoveryUri = "lumenbox://org#server=https%3A%2F%2Forg.example%3A8443"
    private val signInCodeUri = "lumenbox://pair#server=https%3A%2F%2Forg.example%3A8443&code=fixture-code"
    private val serverUrl = "https://org.example:8443"

    @Test
    fun coldStartCallbackWithoutPendingSignInShowsExpiredRequest() {
        val redirect = BuildConfig.ORGANISATION_OAUTH_REDIRECT
        assumeTrue(redirect == "lumenbox://oauth/callback")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertNoPersistedInstallationData(context)
        launchDeepLink("$redirect?code=fixture&state=test").use {
            assertTextVisible(context.getString(R.string.organisation_sign_in_login_expired))
            assertNoPersistedInstallationData(context)
        }
    }

    @Test
    fun anAddressLinkGoesToItsSignInWithTheAddressFilledIn() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertNoPersistedInstallationData(context)
        launchDeepLink(discoveryUri).use { scenario ->
            for (again in listOf(false, true)) {
                if (again) dispatchWarmIntent(scenario, discoveryUri)
                assertTextVisible(context.getString(R.string.organisation_sign_in_title))
                assertTextVisible(serverUrl)
                // No such server: its sign-in options were looked up with no tap, and the page says it was not reached.
                waitForText(context.getString(R.string.organisation_discovery_network))
                // Turning the phone keeps the page, the address and what came of looking it up.
                scenario.recreate()
                assertTextVisible(context.getString(R.string.organisation_sign_in_title))
                assertTextVisible(serverUrl)
                waitForText(context.getString(R.string.organisation_discovery_network))
                clickText(context.getString(R.string.pairing_back))
                assertHomeScreen(context)
                assertTextNotVisible(context.getString(R.string.organisation_sign_in_title))
                assertNoPersistedInstallationData(context)
            }
        }
    }

    @Test
    fun aSignInCodeLinkGoesTheWayAScannedCodeGoes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertNoPersistedInstallationData(context)
        launchDeepLink(signInCodeUri).use { scenario ->
            var originalActivity: MainActivity? = null
            scenario.onActivity { originalActivity = it }
            val title = context.getString(R.string.scan_sign_in_failed)
            // No such server: it cannot say what the code is, and the code stays on the phone.
            waitForText(context.getString(R.string.organisation_code_network))
            assertTextVisible(title)
            assertTextNotVisible(serverUrl)

            // Turning the phone keeps the page, and does not ask about the same code again.
            scenario.recreate()
            assertTextVisible(title)
            clickText(context.getString(R.string.pairing_cancel))
            assertTextNotVisible(title)
            assertHomeScreen(context)
            scenario.recreate()
            assertHomeScreen(context)
            assertTextNotVisible(title)

            scenario.onActivity { originalActivity = it }
            dispatchWarmIntent(scenario, signInCodeUri)
            waitForText(title)
            scenario.onActivity { assertSame(originalActivity, it) }
            assertNoPersistedInstallationData(context)
        }
    }

    @Test
    fun unsafeOrganisationDestinationIsRejected() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val unsafeLinks = listOf(
            "lumenbox://org#server=http%3A%2F%2Forg.example" to R.string.organisation_external_link_invalid,
            "lumenbox://pair#server=http%3A%2F%2Forg.example&code=fixture-code" to R.string.organisation_external_link_invalid,
            "lumenbox://pair#server=https%3A%2F%2Forg.example&code=fixture-code&hostPub=personal" to
                R.string.organisation_external_link_invalid,
            "lumenbox://pair#%73erver=https%3A%2F%2Forg.example&%63ode=fixture-code" to R.string.scan_where,
        )
        for ((uri, message) in unsafeLinks) {
            assertNoPersistedInstallationData(context)
            launchDeepLink(uri).use {
                waitForText(context.getString(R.string.pairing_cancel))
                composeRule.onNodeWithTag("scan-message").assertIsDisplayed().assertTextEquals(context.getString(message))
                assertTextNotVisible(context.getString(R.string.organisation_sign_in_title))
                clickText(context.getString(R.string.pairing_cancel))
                assertHomeScreen(context)
                assertNoPersistedInstallationData(context)
            }
        }
    }

    @Test
    fun cancelledPairingStaysClosedAfterRecreationButANewIntentCanOpenIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val uri = personalPairingUri()
        val title = context.getString(R.string.scan_connect_failed)
        launchDeepLink(uri).use { scenario ->
            assertTextVisible(title)
            clickText(context.getString(R.string.pairing_cancel))
            assertHomeScreen(context)
            scenario.recreate()
            assertHomeScreen(context)
            assertTextNotVisible(title)
            dispatchWarmIntent(scenario, uri)
            assertTextVisible(title)
            assertNoPersistedInstallationData(context)
        }
    }

    @Test
    fun recoverySkipsCancelledOfferButKeepsNewLinkUntilRetry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val health = (context.applicationContext as HealthApplication).health
        val title = context.getString(R.string.scan_connect_failed)
        val uri = personalPairingUri()
        launchDeepLink(uri).use { scenario ->
            assertTextVisible(title)
            clickText(context.getString(R.string.pairing_cancel))
            assertHomeScreen(context)
            // Simulate process recovery without killing the instrumentation runner.
            for (resend in listOf(false, true)) {
                scenario.onActivity {
                    health.javaClass.getDeclaredField("safe").apply {
                        isAccessible = true
                        setBoolean(health, true)
                    }
                }
                try {
                    scenario.recreate()
                    if (resend) {
                        // ActivityScenario tracks recreations by URI, so distinguish deliveries by extra.
                        scenario.onActivity {
                            it.startActivity(viewIntent(uri).putExtra("redelivery", true))
                        }
                        // An idle main queue does not mean Android has delivered onNewIntent yet.
                        composeRule.waitUntil(timeoutMillis = 5_000L) {
                            var delivered = false
                            scenario.onActivity { delivered = it.intent.getBooleanExtra("redelivery", false) }
                            delivered
                        }
                    }
                    scenario.onActivity { activity ->
                        val content = activity.findViewById<ViewGroup>(android.R.id.content)
                        val retry = content.descendants.filterIsInstance<Button>()
                            .single { it.text == activity.getString(R.string.health_retry) }
                        assertTrue("Recovery retry button did not handle the click", retry.performClick())
                    }
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                } finally {
                    if (health.begin()) health.retry()
                }
                if (resend) {
                    assertTextVisible(title)
                } else {
                    assertHomeScreen(context)
                    assertTextNotVisible(title)
                }
            }
            assertNoPersistedInstallationData(context)
        }
    }

    private fun launchDeepLink(uri: String): ActivityScenario<MainActivity> =
        ActivityScenario.launch<MainActivity>(viewIntent(uri)).also { composeRule.waitForIdle() }

    private fun dispatchWarmIntent(scenario: ActivityScenario<MainActivity>, uri: String) {
        scenario.onActivity { activity ->
            activity.startActivity(viewIntent(uri).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        composeRule.waitForIdle()
    }

    private fun viewIntent(uri: String): Intent =
        Intent(InstrumentationRegistry.getInstrumentation().targetContext, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(uri)
        }

    private fun personalPairingUri(): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val hostPublicKey = encoder.encodeToString(
            X25519Keypair.fromPrivateSeed(ByteArray(32) { (it + 1).toByte() }).publicKey,
        )
        val pairSecret = encoder.encodeToString(ByteArray(32) { (0x10 + it).toByte() })
        val expiry = System.currentTimeMillis() / 1_000L + 600L
        return "lumenbox://pair#hostPub=$hostPublicKey" +
            "&relay=wss%3A%2F%2Frelay.example.net%2Fv1&route=rt_device_test" +
            "&pairSecret=$pairSecret&exp=$expiry"
    }

    private fun assertTextVisible(text: String) {
        waitForText(text)
        composeRule.onNodeWithText(text, substring = false).assertIsDisplayed()
    }

    private fun assertTextNotVisible(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(text, substring = false).fetchSemanticsNodes().isEmpty()
        }
    }

    /** Long enough for a server or a Mac that is not there to be given up on. */
    private fun waitForText(text: String) = composeRule.waitUntil(timeoutMillis = 30_000L) {
        composeRule.onAllNodesWithText(text, substring = false).fetchSemanticsNodes().isNotEmpty()
    }

    private fun assertHomeScreen(context: Context) {
        val scanButtonText = context.getString(R.string.scan_title)
        assertTextVisible(scanButtonText)
        composeRule.onNodeWithText(scanButtonText, substring = false).assertIsEnabled()
    }

    private fun assertNoPersistedInstallationData(context: Context) {
        assertTrue(
            "An unconfirmed external link created an installation",
            AppInstallationStore.get(context).listConnections().isEmpty(),
        )
        assertTrue(
            "An unconfirmed external link created installation files",
            File(context.noBackupFilesDir, "installations").listFiles().orEmpty().isEmpty(),
        )
        assertTrue(
            "An unconfirmed external link created vault files",
            File(context.noBackupFilesDir, "lumenbox_vault").listFiles().orEmpty().isEmpty(),
        )
    }

    private fun clickText(text: String) {
        composeRule.onNodeWithText(text, substring = false).performClick()
        composeRule.waitForIdle()
    }
}
