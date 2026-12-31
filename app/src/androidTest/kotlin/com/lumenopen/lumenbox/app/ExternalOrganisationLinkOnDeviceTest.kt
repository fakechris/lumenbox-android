package com.lumenopen.lumenbox.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.widget.Button
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
    fun coldStartDiscoveryLinkShowsDestinationAndCancelKeepsThePriorScreen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertNoPersistedInstallationData(context)
        launchDeepLink(discoveryUri).use {
            assertTextVisible(context.getString(R.string.organisation_discovery_confirm_title))
            assertTextVisible(serverUrl)
            clickText(context.getString(R.string.pairing_cancel))

            assertTextNotVisible(context.getString(R.string.organisation_discovery_confirm_title))
            assertTextNotVisible(context.getString(R.string.organisation_sign_in_title))
            assertTextNotVisible(context.getString(R.string.pairing_confirm))
            assertHomeScreen(context)
            assertNoPersistedInstallationData(context)
        }
    }

    @Test
    fun coldStartSignInCodeLinkSignsInOnlyOnceConfirmed() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertNoPersistedInstallationData(context)
        launchDeepLink(signInCodeUri).use { scenario ->
            val confirmTitle = context.getString(R.string.organisation_code_confirm_title)
            assertTextVisible(confirmTitle)
            assertTextVisible(context.getString(R.string.organisation_code_confirm_message))
            assertTextVisible(serverUrl)
            assertTextNotVisible(context.getString(R.string.pairing_confirm))

            clickText(context.getString(R.string.organisation_code_sign_in))

            // No such server: the code never leaves the phone, and scanning again is one tap away.
            val failure = context.getString(R.string.organisation_code_network)
            composeRule.waitUntil(timeoutMillis = 30_000L) {
                composeRule.onAllNodesWithText(failure).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(context.getString(R.string.organisation_discovery_scan_again))
                .performScrollTo().assertIsDisplayed()
            assertTextNotVisible(confirmTitle)
            assertTextNotVisible(context.getString(R.string.organisation_discovery_prefilled))
            assertNoPersistedInstallationData(context)

            // The link was answered: turning the phone does not ask about the same code again.
            scenario.recreate()
            assertHomeScreen(context)
            assertTextNotVisible(confirmTitle)
        }
    }

    @Test
    fun warmStartDiscoveryIntentCanBeCancelledAndRetriedOnTheSameActivity() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertNoPersistedInstallationData(context)
        launchDeepLink(discoveryUri).use { scenario ->
            var originalActivity: MainActivity? = null
            scenario.onActivity { originalActivity = it }

            assertTextVisible(context.getString(R.string.organisation_discovery_confirm_title))
            assertTextVisible(context.getString(R.string.organisation_discovery_confirm_message))
            assertTextVisible(serverUrl)
            clickText(context.getString(R.string.pairing_cancel))
            assertTextNotVisible(context.getString(R.string.organisation_discovery_confirm_title))
            assertTextNotVisible(context.getString(R.string.organisation_sign_in_title))
            assertHomeScreen(context)
            assertNoPersistedInstallationData(context)
            scenario.onActivity { assertSame(originalActivity, it) }

            dispatchWarmIntent(scenario, discoveryUri)
            assertTextVisible(context.getString(R.string.organisation_discovery_confirm_title))
            assertTextVisible(context.getString(R.string.organisation_discovery_confirm_message))
            assertTextVisible(serverUrl)
            clickText(context.getString(R.string.pairing_cancel))
            assertTextNotVisible(context.getString(R.string.organisation_discovery_confirm_title))
            assertTextNotVisible(context.getString(R.string.organisation_sign_in_title))
            assertHomeScreen(context)
            assertNoPersistedInstallationData(context)
            scenario.onActivity { assertSame(originalActivity, it) }
        }
    }

    @Test
    fun warmStartSignInCodeIntentCanBeCancelledAndRetriedOnTheSameActivity() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertNoPersistedInstallationData(context)
        launchDeepLink(signInCodeUri).use { scenario ->
            var originalActivity: MainActivity? = null
            scenario.onActivity { originalActivity = it }

            assertTextVisible(context.getString(R.string.organisation_code_confirm_title))
            assertTextVisible(context.getString(R.string.organisation_code_confirm_message))
            assertTextVisible(serverUrl)
            assertTextNotVisible(context.getString(R.string.pairing_confirm))
            clickText(context.getString(R.string.pairing_cancel))
            assertTextNotVisible(context.getString(R.string.organisation_code_confirm_title))
            assertTextNotVisible(context.getString(R.string.organisation_sign_in_title))
            assertHomeScreen(context)
            assertNoPersistedInstallationData(context)
            scenario.onActivity { assertSame(originalActivity, it) }

            dispatchWarmIntent(scenario, signInCodeUri)
            assertTextVisible(context.getString(R.string.organisation_code_confirm_title))
            assertTextVisible(context.getString(R.string.organisation_code_confirm_message))
            assertTextVisible(serverUrl)
            assertTextNotVisible(context.getString(R.string.pairing_confirm))
            clickText(context.getString(R.string.pairing_cancel))
            assertTextNotVisible(context.getString(R.string.organisation_code_confirm_title))
            assertTextNotVisible(context.getString(R.string.organisation_sign_in_title))
            assertHomeScreen(context)
            assertNoPersistedInstallationData(context)
            scenario.onActivity { assertSame(originalActivity, it) }
        }
    }

    @Test
    fun unsafeOrganisationDestinationIsRejectedWithoutOpeningPersonalPairing() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val unsafeLinks = listOf(
            "lumenbox://org#server=http%3A%2F%2Forg.example",
            "lumenbox://pair#server=http%3A%2F%2Forg.example&code=fixture-code",
            "lumenbox://pair#server=https%3A%2F%2Forg.example&code=fixture-code&hostPub=personal",
            "lumenbox://pair#%73erver=https%3A%2F%2Forg.example&%63ode=fixture-code",
        )
        for (uri in unsafeLinks) {
            assertNoPersistedInstallationData(context)
            launchDeepLink(uri).use {
                assertTextVisible(context.getString(R.string.organisation_external_link_invalid))
                assertTextNotVisible(context.getString(R.string.organisation_discovery_confirm_title))
                assertTextNotVisible(context.getString(R.string.organisation_code_confirm_title))
                assertTextNotVisible(context.getString(R.string.pairing_confirm))
                assertTextNotVisible(context.getString(R.string.organisation_sign_in_title))

                clickText(context.getString(R.string.pairing_cancel))
                assertTextNotVisible(context.getString(R.string.organisation_external_link_invalid))
                assertHomeScreen(context)
                assertNoPersistedInstallationData(context)
            }
        }
    }

    @Test
    fun personalPairingLinkStillOpensItsExistingConfirmation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertNoPersistedInstallationData(context)
        launchDeepLink(personalPairingUri()).use {
            assertTextVisible(context.getString(R.string.pairing_confirm))
            assertTextNotVisible(context.getString(R.string.organisation_discovery_confirm_title))
            assertNoPersistedInstallationData(context)
        }
    }

    @Test
    fun cancelledPairingStaysClosedAfterRecreationButANewIntentCanOpenIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val uri = personalPairingUri()
        val title = context.getString(R.string.pairing_confirm)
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
        val title = context.getString(R.string.pairing_confirm)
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
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(text, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(text, substring = false).assertIsDisplayed()
    }

    private fun assertTextNotVisible(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(text, substring = false).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun assertHomeScreen(context: Context) {
        val scanButtonText = context.getString(R.string.pairing_scan)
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
