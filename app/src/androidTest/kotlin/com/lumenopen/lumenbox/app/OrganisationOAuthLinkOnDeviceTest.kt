package com.lumenopen.lumenbox.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.OrganisationSignInScreen
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class OrganisationOAuthLinkOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val files = TemporaryFolder()

    @Test
    fun standardBuildRoutesOrganisationCallbackWithoutDomainVerification() {
        val redirect = BuildConfig.ORGANISATION_OAUTH_REDIRECT
        assumeTrue(!redirect.startsWith("https://"))
        assertEquals("lumenbox://oauth/callback", redirect)
        val activity = compose.activity
        assertTrue(organisationOAuthLinkIsVerified(activity))
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("$redirect?code=fixture&state=test"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage(activity.packageName)
        assertEquals(activity.componentName, intent.resolveActivity(activity.packageManager))
        val explanation = activity.getString(R.string.organisation_sign_in_login_expired)
        compose.runOnUiThread { activity.startActivity(intent) }
        compose.waitUntil(timeoutMillis = 5_000L) {
            compose.onAllNodesWithText(explanation).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(explanation).assertIsDisplayed()
    }

    @Test
    fun unverifiedAppLinkExplainsWhyBeforeOpeningTheBrowser() {
        val redirect = BuildConfig.ORGANISATION_OAUTH_REDIRECT
        assumeTrue(
            redirect == "https://return.example/oauth/callback" &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
        )
        val started = AtomicBoolean()
        val vault = InMemoryKeyStoreVault()
        val store = InstallationStore(vault, files.newFolder())
        val client = PkceOAuthClient(
            unauthenticatedRoundTrip = { _, request ->
                val body = when (request.path) {
                    "/api/v1/meta" -> """{"api":"1.7","server":"0.4.13","installation":{"mode":"organisation"},"capabilities":[],"preview":[]}"""
                    "/api/v1/auth/providers" -> """{"items":[{"id":"dingtalk","type":"dingtalk","displayName":"Test provider"}]}"""
                    else -> {
                        started.set(true)
                        error("The browser must not be opened for an unsupported return")
                    }
                }
                TransportResponse(200, body = body.encodeToByteArray())
            },
            configuredRedirectUri = redirect,
        )
        val manager = OrganisationTokenManager(store, vault, files.newFolder(), refreshRoundTrip = { _, _ -> error("No refresh") })
        val coordinator = OrganisationSessionCoordinator(store, vault, client, manager)
        runBlocking { coordinator.discoverProviders("https://organisation.example") }
        val providerButton = compose.activity.getString(R.string.organisation_sign_in_provider_button, "Test provider")
        val explanation = compose.activity.getString(R.string.sign_in_oauth_link_unverified)
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    val state by coordinator.onboardingState.collectAsState()
                    OrganisationSignInScreen(state, coordinator, onClose = {}, initialServerUrl = "https://organisation.example")
                }
            }
        }
        compose.onNodeWithText(providerButton).performScrollTo().performClick()
        compose.onNodeWithText(explanation).performScrollTo().assertIsDisplayed()
        assertFalse(started.get())
    }
}
