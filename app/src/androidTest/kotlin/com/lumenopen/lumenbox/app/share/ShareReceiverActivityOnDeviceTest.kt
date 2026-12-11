package com.lumenopen.lumenbox.app.share

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.AppInstallationStore
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.security.MeAppLockController
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The activity another app's share opens (`INV-2276`), on a device: the system's own share intents
 * reach it, and a phone with nothing to send to says so — in the sheet, over nothing of this app —
 * and makes no installation doing it. With the app lock on it is covered as the app is
 * (`INV-2763`): from the start, again on coming back from the background, and uncovered only by a
 * credential given while it is at the front. The system's prompt itself is not opened here — no
 * emulator has a credential — the sheet's own side of that asking is answered in its place. The
 * sheet with somewhere to send is `ShareIntakeSheetOnDeviceTest`; the words are read in the
 * device's own language.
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

    /** A page's address, as the system's share panel hands it to this app's receiver. */
    private fun aTextShare(context: Context): Intent =
        Intent(context, ShareReceiverActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "A page")
            .putExtra(Intent.EXTRA_TEXT, "https://example.com/a-page")

    /** The app lock on for [test], as the 「我」 tab's switch leaves it, and back to how the phone had it. */
    private fun withTheAppLockOn(test: () -> Unit) {
        val lock = MeAppLockController(InstrumentationRegistry.getInstrumentation().targetContext)
        val wasOn = lock.lockEnabled
        if (!wasOn) lock.enable()
        try {
            test()
        } finally {
            if (wasOn) lock.enable() else lock.disable()
        }
    }

    private fun assertNowhere(text: String, because: String) {
        composeRule.waitUntil(timeoutMillis = 20_000L) { composeRule.onAllNodesWithText(text, substring = false).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun withTheAppLockOnTheSheetIsCoveredUntilACredentialIsGivenWhileTheSheetIsThere() {
        withTheAppLockOn {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            ActivityScenario.launch<ShareReceiverActivity>(aTextShare(context)).use { scenario ->
                assertVisible(context.getString(R.string.share_locked))

                // The credential was not given.
                scenario.onActivity { activity -> activity.lifecycleScope.launch { activity.unlockWith { false } } }
                composeRule.waitForIdle()
                assertVisible(context.getString(R.string.share_locked))
                assertNowhere(context.getString(R.string.share_no_installation), "nothing of this phone is said while it is covered")

                // Given, with the sheet at the front.
                scenario.onActivity { activity -> activity.lifecycleScope.launch { activity.unlockWith { true } } }
                assertVisible(context.getString(R.string.share_no_installation))
                assertNowhere(context.getString(R.string.share_locked), "uncovered")
            }
        }
    }

    @Test
    fun aSheetUncoveredIsCoveredAgainWhenItComesBackFromTheBackground() {
        withTheAppLockOn {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            ActivityScenario.launch<ShareReceiverActivity>(aTextShare(context)).use { scenario ->
                scenario.onActivity { activity -> activity.lifecycleScope.launch { activity.unlockWith { true } } }
                assertVisible(context.getString(R.string.share_no_installation))

                // Away and back, as switching to another app and returning is.
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)

                assertVisible(context.getString(R.string.share_locked))
                assertNowhere(context.getString(R.string.share_no_installation), "covered again: nothing of this phone is said until the credential is given again")
            }
        }
    }

    @Test
    fun aCredentialGivenAfterTheSheetStoppedUncoversNothing() {
        withTheAppLockOn {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val answer = CompletableDeferred<Unit>()
            val asking = AtomicBoolean(true)
            ActivityScenario.launch<ShareReceiverActivity>(aTextShare(context)).use { scenario ->
                scenario.onActivity { activity ->
                    activity.lifecycleScope.launch { asking.set(activity.unlockWith { answer.await(); true }) }
                }
                scenario.moveToState(Lifecycle.State.CREATED)

                // The success lands with the sheet stopped.
                answer.complete(Unit)
                composeRule.waitUntil(timeoutMillis = 20_000L) { !asking.get() }
                scenario.onActivity { assertFalse("a success that landed after the sheet stopped uncovered nothing", asking.get()) }

                scenario.moveToState(Lifecycle.State.RESUMED)
                assertVisible(context.getString(R.string.share_locked))
            }
        }
    }

    @Test
    fun aLockSwitchedOnWhileTheSheetWasAwayCoversItWhenItComesBack() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // The app's own controller, as the 「我」 tab's switch goes through: not the sheet's.
        val asTheAppHasIt = MeAppLockController(context)
        assertTrue("this test needs a phone with the app lock off", !asTheAppHasIt.lockEnabled)
        try {
            ActivityScenario.launch<ShareReceiverActivity>(aTextShare(context)).use { scenario ->
                assertVisible(context.getString(R.string.share_no_installation))

                // The person goes from the sheet into the app and switches the lock on there, and comes back.
                scenario.moveToState(Lifecycle.State.CREATED)
                asTheAppHasIt.enable()
                scenario.moveToState(Lifecycle.State.RESUMED)

                assertVisible(context.getString(R.string.share_locked))
                assertNowhere(context.getString(R.string.share_no_installation), "the lock is on now: nothing of this phone is said until the credential is given")
            }
        } finally {
            asTheAppHasIt.disable()
        }
    }
}
