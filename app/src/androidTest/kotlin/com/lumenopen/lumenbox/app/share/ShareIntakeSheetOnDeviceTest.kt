package com.lumenopen.lumenbox.app.share

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.MainActivity
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.ui.MeAppearanceState
import com.lumenopen.lumenbox.app.ui.MeTheme
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.conversation.LocalUploadAttachment
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import com.lumenopen.lumenbox.share.RawShare
import com.lumenopen.lumenbox.share.ShareDraft
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The sheet another app's share opens in (`INV-2276`), on a device: what was shared and where it
 * may go are read through the real reader and the real coordinators — over a store of the test's
 * own, with nothing behind it but a transport that answers once, as the installation does when
 * this phone is online — and the send stages the share in the outbox. While the app is locked the
 * sheet names no one and reads nothing. Nothing here reads a word of the interface in any one
 * language beyond what the test itself put there: tags and the agent's own name.
 */
@RunWith(AndroidJUnit4::class)
class ShareIntakeSheetOnDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val roots = mutableListOf<File>()

    @After
    fun removeRoots() {
        roots.forEach { it.deleteRecursively() }
    }

    /** An installation with one agent on it, as this phone has it after one read while it answered. */
    private fun seededStore(learnedHowToStart: Boolean, withConversations: Boolean = false): InstallationStore {
        val root = Files.createTempDirectory("lumenbox-share-sheet").toFile().also { roots += it }
        val store = InstallationStore(InMemoryKeyStoreVault(), File(root, "store"))
        store.addConnection(
            InstallationConnection(
                id = "org-share",
                connId = "c_share",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Share Corp",
                serverOriginOrRelayUrl = "https://share.lumenbox.example",
            ),
        )
        val transport = ApiTransport { req ->
            val json = { text: String -> TransportResponse(200, body = text.toByteArray(StandardCharsets.UTF_8)) }
            when {
                req.path.startsWith("/api/v1/agents?") -> json(
                    """{"items":[{"id":"ada","name":"Ada","title":"engineer","boxId":"box_1","boxName":"Home","teams":[],"status":"idle","isHome":false,"hasDesktop":true}]}""",
                )
                req.path == "/api/v1/meta" -> json(
                    """{"api":"1.27","server":"0.4.28","installation":{"mode":"organisation"},"capabilities":["listConversations","startConversation"],"preview":[]}""",
                )
                req.method == "GET" && req.path.startsWith("/api/v1/conversations?") -> json(
                    """{"items":[{"id":"main-for-ada","agentId":"ada","agentName":"Ada","kind":"main","title":"Ada",
                        "running":false,"canWrite":true,"updatedAt":"2026-12-09T11:00:00Z"},
                        {"id":"conv_personal","agentId":"ada","agentName":"Ada","kind":"other","title":"Personal",
                        "running":false,"canWrite":true,"updatedAt":"2026-12-09T10:00:00Z"}]}""",
                )
                else -> TransportResponse(404, body = """{"code":"api-not-found","error":"no such thing"}""".toByteArray(StandardCharsets.UTF_8))
            }
        }
        val light = LightManagementCoordinator(connectionId = "org-share", store = store, transportProvider = { transport })
        runBlocking {
            light.refreshAgents()
            // What the installation takes is learned while it answers — the sheet itself never asks.
            if (learnedHowToStart) light.refreshConversationCreationSupport()
            if (withConversations) ConversationAndBoardCoordinator(connectionId = "org-share", store = store, transportProvider = { transport }).refreshConversations()
        }
        return store
    }

    private fun read(context: Context, store: InstallationStore): ShareStage.Ready =
        runBlocking {
            ShareIntakeSession.look(context, store, RawShare(subject = null, text = "https://example.com/a-report", streams = emptyList()))
        } as ShareStage.Ready

    /** The sheet on the activity, as the share activity puts it up: [locked] until [unlock] says the credential was given. */
    private fun show(
        stage: ShareStage,
        locked: () -> Boolean,
        unlock: () -> Boolean,
        onSend: suspend (ShareChoice, String) -> Boolean,
        onDone: () -> Unit,
    ) {
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                var unlocked by remember { mutableStateOf(false) }
                ShareIntakeSheet(
                    stage = stage,
                    locked = locked() && !unlocked,
                    onUnlock = {
                        if (unlock()) unlocked = true
                        false
                    },
                    onOpenApp = {},
                    onSend = onSend,
                    onDone = onDone,
                )
            }
        }
    }

    private fun waitUntil(condition: () -> Boolean) {
        composeRule.waitUntil(timeoutMillis = 20_000L) { condition() }
    }

    /** A control's own click, by what it does — not by where on the sheet it lies. */
    private fun click(tag: String) {
        composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun nothingOnScreen(text: String, because: String) {
        composeRule.waitForIdle()
        assertEquals(because, 0, composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun aTextSharedForAnAgentIsStagedWithTheLineAddedUnderIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = seededStore(learnedHowToStart = true)
        val stage = read(context, store)
        assertEquals(listOf("ada"), stage.targets.agents.map { it.id })
        assertTrue("the link is the share's text", stage.draft.text.contains("https://example.com/a-report"))
        val done = AtomicBoolean(false)
        show(
            stage = stage,
            locked = { false },
            unlock = { false },
            onSend = { choice, message -> ShareIntakeSession.send(context, store, stage.connectionId, choice, message, stage.draft) },
            onDone = { done.set(true) },
        )

        waitUntil { composeRule.onAllNodesWithTag("share-send").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("share-send").assertIsNotEnabled()
        click("share-target-ada")
        composeRule.onNodeWithTag("share-note").performTextInput("Summarise this")
        composeRule.onNodeWithTag("share-send").assertIsEnabled()
        click("share-send")
        waitUntil { done.get() }

        // Nothing answered, so the words wait in the outbox as a conversation to open: the share, then the line.
        val waiting = LightManagementCoordinator(connectionId = stage.connectionId, store = store, transportProvider = { null }).undeliveredConversations()
        assertEquals(listOf(stage.draft.text.trim() + "\n\nSummarise this"), waiting.map { it.text })
    }

    @Test
    fun aSendThatCannotBeMadeIsSaidAndTheSheetStays() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // This phone never learned that the installation takes a new conversation.
        val store = seededStore(learnedHowToStart = false)
        val stage = read(context, store)
        val done = AtomicBoolean(false)
        show(
            stage = stage,
            locked = { false },
            unlock = { false },
            onSend = { choice, message -> ShareIntakeSession.send(context, store, stage.connectionId, choice, message, stage.draft) },
            onDone = { done.set(true) },
        )

        waitUntil { composeRule.onAllNodesWithTag("share-send").fetchSemanticsNodes().isNotEmpty() }
        click("share-target-ada")
        composeRule.onNodeWithTag("share-send").assertIsEnabled()
        click("share-send")
        waitUntil { composeRule.onAllNodesWithText(context.getString(R.string.share_send_problem_cannot_start_conversation)).fetchSemanticsNodes().isNotEmpty() }
        composeRule.runOnIdle { assertFalse(done.get()) }

        assertTrue(
            "nothing is staged for a conversation that cannot be opened",
            LightManagementCoordinator(connectionId = stage.connectionId, store = store, transportProvider = { null }).undeliveredConversations().isEmpty(),
        )
    }

    @Test
    fun whileTheAppIsLockedTheSheetNamesNoOneUntilTheCredentialIsGiven() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = seededStore(learnedHowToStart = true)
        val stage = read(context, store)
        val credentialGiven = AtomicBoolean(false)
        show(stage = stage, locked = { true }, unlock = { credentialGiven.get() }, onSend = { _, _ -> false }, onDone = {})

        waitUntil { composeRule.onAllNodesWithTag("share-unlock").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText(context.getString(R.string.share_locked)).assertIsDisplayed()
        nothingOnScreen("Ada", "the sheet names no agent while it is locked")
        nothingOnScreen("example.com/a-report", "and shows nothing of the share")

        click("share-unlock")
        nothingOnScreen("Ada", "a credential not given keeps the sheet locked")

        credentialGiven.set(true)
        click("share-unlock")
        waitUntil { composeRule.onAllNodesWithText("Ada").fetchSemanticsNodes().isNotEmpty() }
    }

    /** The notice the composer and the new-conversation sheet say before a message goes to an organisation's main conversation (`INV-2901`). */
    private fun audienceNotice() = composeRule.onNodeWithText(composeRule.activity.getString(R.string.management_main_conversation_audience))

    /** A file with nothing in it but its own fixture words. */
    private fun fixtureFile() = LocalUploadAttachment(localId = "notes", fileName = "notes.txt", mimeType = "text/plain", bytes = "fixture, nothing sensitive here".toByteArray())

    /** How many files wait to be sent in a conversation of the installation. */
    private fun filesWaitingIn(store: InstallationStore, conversationId: String): Int =
        ConversationAndBoardCoordinator(connectionId = "org-share", store = store, transportProvider = { null }).readCachedMessages(conversationId).sumOf { it.attachments.size }

    /** The real sheet — `ShareReceiver`, as the share activity puts it up — locked, with [unlock] asked for the credential. */
    private fun showTheRealSheet(unlock: suspend () -> Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                MeTheme(MeAppearanceState(context.applicationContext)) {
                    ShareReceiver(
                        raw = RawShare(subject = null, text = "https://example.com/a-report", streams = emptyList()),
                        locked = true,
                        unlock = unlock,
                        onDone = {},
                    )
                }
            }
        }
    }

    @Test
    fun theRealSheetUnlocksOnceTheCredentialIsGiven() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        showTheRealSheet(unlock = { true })
        waitUntil { composeRule.onAllNodesWithTag("share-unlock").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText(context.getString(R.string.share_locked)).assertIsDisplayed()

        click("share-unlock")

        // The credential was given: the sheet stops being locked and goes on to read the share.
        waitUntil { composeRule.onAllNodesWithText(context.getString(R.string.share_locked)).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun theRealSheetStaysLockedWhenTheCredentialIsNotGiven() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        showTheRealSheet(unlock = { false })
        waitUntil { composeRule.onAllNodesWithTag("share-unlock").fetchSemanticsNodes().isNotEmpty() }

        click("share-unlock")
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.share_locked)).assertIsDisplayed()
        composeRule.onNodeWithText("Ada").assertDoesNotExist()
    }

    @Test
    fun beforeAShareGoesToAnOrganisationsMainConversationTheSheetSaysWhoMayReadIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = seededStore(learnedHowToStart = true, withConversations = true)
        val draft = ShareDraft(text = "", attachments = listOf(fixtureFile()), rejections = emptyList())
        val looked = read(context, store)
        // The share is a file here, with nothing else in it.
        val stage = ShareStage.Ready(looked.connectionId, looked.targets, draft)
        val sent = AtomicBoolean(false)
        val send: suspend (ShareChoice, String) -> Boolean = { choice, message -> ShareIntakeSession.send(context, store, stage.connectionId, choice, message, draft) }
        val show = {
            sent.set(false)
            show(stage, locked = { false }, unlock = { false }, onSend = send, onDone = { sent.set(true) })
        }

        // The agent's entrance: its conversation on the installation is its main one.
        show()
        waitUntil { composeRule.onAllNodesWithTag("share-target-ada").fetchSemanticsNodes().isNotEmpty() }
        audienceNotice().assertDoesNotExist()
        assertEquals("nothing is waiting to be sent yet", 0, filesWaitingIn(store, "main-for-ada"))
        click("share-target-ada")
        audienceNotice().assertIsDisplayed()
        assertEquals("the notice is up before anything is queued", 0, filesWaitingIn(store, "main-for-ada"))
        click("share-send")
        waitUntil { sent.get() }
        assertEquals("the file went to the agent's main conversation", 1, filesWaitingIn(store, "main-for-ada"))

        // The conversation's entrance: the same conversation, picked as itself.
        show()
        waitUntil { composeRule.onAllNodesWithTag("share-choose-conversation").fetchSemanticsNodes().isNotEmpty() }
        click("share-choose-conversation")
        waitUntil { composeRule.onAllNodesWithTag("share-target-main-for-ada").fetchSemanticsNodes().isNotEmpty() }
        audienceNotice().assertDoesNotExist()
        click("share-target-main-for-ada")
        audienceNotice().assertIsDisplayed()
        assertEquals("still nothing is queued", 1, filesWaitingIn(store, "main-for-ada"))
        click("share-send")
        waitUntil { sent.get() }
        assertEquals("and went there too", 2, filesWaitingIn(store, "main-for-ada"))

        // For contrast, a personal conversation of the same installation.
        show()
        waitUntil { composeRule.onAllNodesWithTag("share-choose-conversation").fetchSemanticsNodes().isNotEmpty() }
        click("share-choose-conversation")
        waitUntil { composeRule.onAllNodesWithTag("share-target-conv_personal").fetchSemanticsNodes().isNotEmpty() }
        click("share-target-conv_personal")
        audienceNotice().assertDoesNotExist()
        click("share-send")
        waitUntil { sent.get() }
        assertEquals("it went to the personal conversation", 1, filesWaitingIn(store, "conv_personal"))
        assertEquals("and nowhere else", 2, filesWaitingIn(store, "main-for-ada"))

        // For contrast, a personal Mac: there is nobody else to say it of.
        val ownMac = ShareStage.Ready(
            "org-share",
            ShareTargets.of(
                agents = listOf(AgentDesktopSummary(id = "ada", name = "Ada")),
                conversations = listOf(ConversationSummary("main-for-ada", "Ada", "ada", kind = "main")),
                startsInMainConversation = true,
                isOrganisation = false,
            ),
            draft,
        )
        show(stage = ownMac, locked = { false }, unlock = { false }, onSend = { _, _ -> false }, onDone = {})
        waitUntil { composeRule.onAllNodesWithTag("share-target-ada").fetchSemanticsNodes().isNotEmpty() }
        click("share-target-ada")
        audienceNotice().assertDoesNotExist()
    }
}
