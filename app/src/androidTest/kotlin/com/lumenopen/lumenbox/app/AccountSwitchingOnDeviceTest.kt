package com.lumenopen.lumenbox.app

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.storage.InstallationConnection
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** The whole app with two accounts whose servers do not answer: switching, and signing out of the one shown. */
@RunWith(AndroidJUnit4::class)
class AccountSwitchingOnDeviceTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    private var foundEmpty = false

    private fun stored(): List<File> = listOf("installations", "lumenbox_vault")
        .map { File(instrumentation.targetContext.noBackupFilesDir, it) }.filter(File::exists)
        .flatMap { folder -> checkNotNull(folder.listFiles()) { "$folder cannot be read, so it is not known to be empty" }.toList() }

    /** The app's own store is used, so once its activity is gone it is left as empty as it was found, and never otherwise. */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun after() {
            if (!foundEmpty) return
            accounts.forEach { (id, _) -> if (store.findById(id) != null) store.wipeConnection(id) }
            stored().forEach { it.deleteRecursively() }
        }
    }).around(compose)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val store = AppInstallationStore.get(instrumentation.targetContext)
    private val accounts = listOf("org-walk-acme" to "Acme Studio", "org-walk-lab" to "River Lab")

    @Before
    fun signIn() {
        assertEquals("this phone already has an account", 0, store.listConnections().size)
        // A list the store could not read looks empty too: what is on the disk says whether it is.
        assertEquals("this phone already has an account's files", emptyList<File>(), stored())
        foundEmpty = true
        for ((id, name) in accounts) {
            store.addConnection(InstallationConnection(id, "conn-$id", InstallationConnection.Kind.ORGANISATION, name, "https://127.0.0.1:9"))
        }
        store.selectActiveInstallation(accounts[0].first)
        runBlocking {
            ConversationAndBoardCoordinator(accounts[0].first, store, { null }).sendMessageWithAttachments("chat", "Never sent")
        }
    }

    private fun words(id: Int, vararg of: Any) = compose.activity.getString(id, *of)

    private fun awaiting(what: String, happened: () -> Boolean) = compose.waitUntil(what, 30_000, happened)

    private fun await(tag: String, step: String) = awaiting("$tag, $step") { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    /** Android 13 only, as the scan's pictures are. */
    private fun picture(name: String) {
        if (Build.VERSION.SDK_INT < 33) return
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        compose.waitForIdle()
        SystemClock.sleep(300) // the window's own fade
        val screen = instrumentation.uiAutomation.takeScreenshot() ?: return
        val language = compose.activity.resources.configuration.locales[0].language
        File(folder).mkdirs()
        File(folder, "android-account-$name-$language.png").outputStream().use { screen.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun switchingStaysOnThePageAndSigningOutShowsTheNextAccount() {
        val (acme, lab) = accounts.map { it.first }
        await("shell-tab-me", "at the start")
        compose.onNodeWithTag("shell-tab-me").performClick()
        await("me-installation-row-$lab", "the account page opened")
        compose.onNodeWithTag("me-installation-row-$acme").assertIsSelected()
        picture("list")

        compose.onNodeWithTag("me-installation-row-$lab").performScrollTo().performClick()
        awaiting("River Lab shown") { store.activeInstallationId.value == lab }
        await("me-installation-row-$acme", "after the first switch")
        compose.onNodeWithTag("me-installation-row-$lab").assertIsSelected()
        compose.onNodeWithTag("me-installation-row-$acme").performScrollTo().performClick()
        awaiting("Acme Studio shown again") { store.activeInstallationId.value == acme }
        await("me-sign-out", "after the second switch")

        compose.onNodeWithTag("me-sign-out").performScrollTo().assertTextEquals(words(R.string.me_leave_org, "Acme Studio"))
        picture("foot")
        compose.onNodeWithTag("me-sign-out").performClick()
        await("leave-account", "signing out")
        compose.onNodeWithText(words(R.string.me_leave_org_title, "Acme Studio")).assertIsDisplayed()
        compose.onNodeWithTag("leave-account-unsent").assertTextEquals(words(R.string.me_leave_unsent, 1))
        picture("question")
        compose.onNodeWithTag("leave-account-confirm").performClick()

        // Its server never answers, and it is left all the same: the next account is shown, on this page.
        awaiting("Acme Studio left") { store.findById(acme) == null }
        await("me-installation-row-$lab", "after signing out")
        compose.onNodeWithTag("me-installation-row-$lab").assertIsSelected()
        compose.onNodeWithTag("me-installation-row-$acme").assertDoesNotExist()
        assertEquals(lab, store.activeInstallationId.value)
        picture("next")

        // The last one leaves the page an app that was never signed in opens on.
        compose.onNodeWithTag("me-sign-out").performScrollTo().performClick()
        await("leave-account", "the last account")
        compose.onNodeWithTag("leave-account-unsent").assertDoesNotExist()
        compose.onNodeWithTag("leave-account-confirm").performClick()
        awaiting("the last account left") { store.listConnections().isEmpty() }
        awaiting("the first screen") { compose.onAllNodesWithText(words(R.string.scan_title)).fetchSemanticsNodes().isNotEmpty() }
    }
}
