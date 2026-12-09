package com.lumenopen.lumenbox.app.share

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.AppInstallationStore
import com.lumenopen.lumenbox.app.R
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The activity another app's share opens (`INV-2276`), on a device: the system's own share intents
 * reach it, and a phone with nothing to send to says so — in the sheet, over nothing of this app —
 * and makes no installation doing it. The sheet with somewhere to send is
 * `ShareIntakeSheetOnDeviceTest`; the words are read in the device's own language.
 */
@RunWith(AndroidJUnit4::class)
class ShareReceiverActivityOnDeviceTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun aSharedTextOnAPhoneWithNothingToSendToSaysSoAndMakesNothing() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("this test needs a phone with no installation", AppInstallationStore.get(context).listConnections().isEmpty())

        // As the system's share panel hands it over: to this app's receiver by name.
        val share = Intent(context, ShareReceiverActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "A page")
            .putExtra(Intent.EXTRA_TEXT, "https://example.com/a-page")
        ActivityScenario.launch<ShareReceiverActivity>(share).use { scenario ->
            assertVisible(context.getString(R.string.share_title))
            assertVisible(context.getString(R.string.share_no_installation))
            assertVisible(context.getString(R.string.share_open_app))
            assertTrue("a share with nowhere to go made an installation", AppInstallationStore.get(context).listConnections().isEmpty())
            scenario.onActivity { it.finish() }
        }

        assertTrue(
            "a share left installation files behind",
            File(context.noBackupFilesDir, "installations").listFiles().orEmpty().isEmpty(),
        )
        assertTrue(
            "a share left vault files behind",
            File(context.noBackupFilesDir, "lumenbox_vault").listFiles().orEmpty().isEmpty(),
        )
    }

    private fun assertVisible(text: String) {
        composeRule.waitUntil(timeoutMillis = 20_000L) {
            composeRule.onAllNodesWithText(text, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(text, substring = false).assertIsDisplayed()
    }
}
