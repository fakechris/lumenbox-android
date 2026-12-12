package com.lumenopen.lumenbox.app.share

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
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
import com.lumenopen.lumenbox.share.ShareSendException
import com.lumenopen.lumenbox.share.ShareSendProblem
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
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
 * sheet names no one and reads nothing; made again under the person or under its send, it keeps
 what was picked and written, and lets one send be one. Nothing here reads a word of the
 * interface in any one language beyond what the test itself put there: tags and the agent's own
 * name.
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

    /**
     * The sheet on the activity, as the share activity puts it up: [locked] until [unlock] says the
     * credential was given, and — given a [store] — looking again as the activity has it look.
     */
    private fun show(
        stage: ShareStage,
        locked: () -> Boolean,
        unlock: () -> Boolean,
        onSend: suspend (ShareChoice, String) -> ShareSent,
        store: InstallationStore? = null,
        onCarryAgain: suspend (String) -> Boolean = { _ -> true },
        onDone: () -> Unit,
    ) {
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                var unlocked by remember { mutableStateOf(false) }
                // The stage is the receiver's to replace, as the share activity holds it.
                var shown by remember { mutableStateOf(stage) }
                val scope = rememberCoroutineScope()
                ShareIntakeSheet(
                    stage = shown,
                    locked = locked() && !unlocked,
                    onUnlock = {
                        if (unlock()) unlocked = true
                        false
                    },
                    onOpenApp = {},
                    onSend = onSend,
                    onCarryAgain = onCarryAgain,
                    onLookAgain = {
                        // As the share activity has it look again: the places as they are now, into the stage.
                        if (store != null) {
                            (shown as? ShareStage.Ready)?.let { ready ->
                                scope.launch { shown = ShareIntakeSession.lookAgain(store, ready) }
                            }
                        }
                    },
                    onDone = onDone,
                )
            }
        }
    }

    private fun waitUntil(condition: () -> Boolean) {
        composeRule.waitUntil(timeoutMillis = 20_000L) { condition() }
    }

    /** How many messages wait to be sent in a conversation of the installation. */
    private fun messagesWaitingIn(store: InstallationStore, conversationId: String): Int =
        ConversationAndBoardCoordinator(connectionId = "org-share", store = store, transportProvider = { null }).readCachedMessages(conversationId).count { it.pendingSend }

    /** How many messages wait to be sent anywhere in the installation: one for every record of one. */
    private fun recordsWaitingIn(store: InstallationStore): Int =
        ConversationAndBoardCoordinator(connectionId = "org-share", store = store, transportProvider = { null }).pendingPromptCount()

    @Test
    fun aPlaceThatBecameOneOthersCanReadAfterTheSheetWasMadeIsNotSentToOnTheWordThatWasGiven() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // The sheet is made when this phone knows no main conversation of Ada's, and has not heard
        // that the installation opens one in the agent's own: nothing is said of other members then.
        val store = seededStore(learnedHowToStart = false)
        val stage = read(context, store)
        assertFalse("no notice is due when the sheet is made", stage.targets.agents.single().seenByOtherMembers)
        val done = AtomicBoolean(false)
        show(
            stage = stage,
            locked = { false },
            unlock = { false },
            onSend = { choice, message -> ShareIntakeSession.send(context, store, stage.connectionId, choice, message, stage.draft) },
            store = store,
            onDone = { done.set(true) },
        )
        waitUntil { tagged("share-send") }
        click("share-target-ada")
        val notice = context.getString(R.string.management_main_conversation_audience)
        assertEquals("nothing is said of other members yet", 0, composeRule.onAllNodesWithText(notice).fetchSemanticsNodes().size)

        // While the sheet is up, the app — or the outbox's worker — reads the installation again and
        // caches Ada's main conversation.
        val asTheInstallationAnswers = ApiTransport {
            TransportResponse(
                200,
                body = """{"items":[{"id":"main-for-ada","agentId":"ada","agentName":"Ada","kind":"main","title":"Ada",
                    "running":false,"canWrite":true,"updatedAt":"2026-12-09T11:00:00Z"}]}""".toByteArray(StandardCharsets.UTF_8),
            )
        }
        runBlocking { ConversationAndBoardCoordinator(connectionId = stage.connectionId, store = store, transportProvider = { asTheInstallationAnswers }).refreshConversations() }

        click("share-send")

        // Nothing is staged on the word that was given. The sheet stays and says why — and, its
        // places read again, says who reads where it goes, as the composer does.
        waitUntil { composeRule.onAllNodesWithText(context.getString(R.string.share_send_problem_others_can_read_now)).fetchSemanticsNodes().isNotEmpty() }
        assertFalse("the sheet stays for the person to look, and to send again", done.get())
        waitUntil { composeRule.onAllNodesWithText(notice).fetchSemanticsNodes().isNotEmpty() }
        audienceNotice().assertIsDisplayed()
        assertEquals("nothing waits in the conversation it would have gone to", 0, messagesWaitingIn(store, "main-for-ada"))
        assertEquals("and no record of it waits anywhere", 0, recordsWaitingIn(store))
        composeRule.onNodeWithTag("share-send").assertIsEnabled()

        // Looked at, the person sends again: now it goes, and the sheet closes.
        click("share-send")
        waitUntil { done.get() }
        assertEquals("sent the second time, after the notice", 1, messagesWaitingIn(store, "main-for-ada"))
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
    fun aShareSavedWhoseOutboxWorkManagerWouldNotCarryIsSaidInTheSheetThatStaysAndAsksAgain() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = seededStore(learnedHowToStart = true)
        val stage = read(context, store)
        val dones = AtomicInteger(0)
        val askings = AtomicInteger(0)
        // Saved, and waiting for a connection — and WorkManager would not take the asking to carry the
        // outbox. It takes it when the person asks again.
        show(
            stage = stage,
            locked = { false },
            unlock = { false },
            onSend = { _, _ -> ShareSent(waiting = true, connectionId = stage.connectionId, carried = false) },
            store = store,
            onCarryAgain = { connectionId -> askings.incrementAndGet() == 1 && connectionId == stage.connectionId },
            onDone = { dones.incrementAndGet() },
        )
        waitUntil { tagged("share-send") }
        click("share-target-ada")
        click("share-send")

        // The sheet is not closed over it: it stays, and says that it is saved and not set to go, where
        // the asking may be made again — and nothing is sent a second time.
        waitUntil { tagged("outbox-not-carried") }
        composeRule.onNodeWithText(context.getString(R.string.outbox_not_carried)).assertIsDisplayed()
        composeRule.onNodeWithTag("share-send").assertIsNotEnabled()
        composeRule.runOnIdle { assertEquals("the sheet stays over a send whose outbox nothing carries", 0, dones.get()) }

        click("outbox-carry-again")
        await("the sheet closes once the asking is taken") { dones.get() == 1 }
        composeRule.waitForIdle()
        assertEquals("closed once, not a second time over the same asking", 1, dones.get())
        assertEquals("asked again once, for the installation the share is on", 1, askings.get())
    }

    @Test
    fun whileTheAppIsLockedTheSheetNamesNoOneUntilTheCredentialIsGiven() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = seededStore(learnedHowToStart = true)
        val stage = read(context, store)
        val credentialGiven = AtomicBoolean(false)
        show(stage = stage, locked = { true }, unlock = { credentialGiven.get() }, onSend = { _, _ -> ShareSent.GONE }, onDone = {})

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

    /** Whether a control of the sheet is there yet. */
    private fun tagged(tag: String): Boolean = composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** Every text on the sheet and on what is under it, as the interface holds them. */
    private fun textsOnScreen(): List<String> =
        runCatching {
            composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
                .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text)?.map { it.text } ?: emptyList() }
        }.getOrElse { listOf("the texts could not be read: $it") }

    /**
     * Waits for [condition] to be so. When it is not so after 20 s the failure says what was on the
     * sheet: the sheet stays up and says why when a send could not be made, which is what a wait for
     * the send's end runs into — and that is more to go on than that the time ran out.
     */
    private fun await(what: String, condition: () -> Boolean) {
        try {
            composeRule.waitUntil(timeoutMillis = 20_000L) { condition() }
        } catch (ranOut: ComposeTimeoutException) {
            throw AssertionError("$what did not happen in 20 s; on screen: ${textsOnScreen()}", ranOut)
        }
    }

    /** What a test of the file share holds on to: the installation the file is queued in, and whether the sheet's send ended. */
    private class FileShare(val store: InstallationStore, val sent: AtomicBoolean)

    /**
     * Puts the sheet up as the share activity does, over an organisation that has one agent, the
     * agent's main conversation and a personal one, with a file alone on it — nothing in the file
     * but its own fixture words. What is shared goes through the real send: it is queued on this
     * phone, for the outbox to carry.
     */
    private fun showAFileShare(): FileShare {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = seededStore(learnedHowToStart = true, withConversations = true)
        val draft = ShareDraft(text = "", attachments = listOf(fixtureFile()), rejections = emptyList())
        val looked = read(context, store)
        val stage = ShareStage.Ready(looked.connectionId, looked.targets, draft)
        val sent = AtomicBoolean(false)
        show(
            stage = stage,
            locked = { false },
            unlock = { false },
            onSend = { choice, message -> ShareIntakeSession.send(context, store, stage.connectionId, choice, message, draft) },
            onDone = { sent.set(true) },
        )
        return FileShare(store, sent)
    }

    /**
     * Both ways into an organisation's main conversation — the agent, whose conversation on the
     * installation is its main one, and that conversation picked as itself — say first who may read
     * it, as the composer does (`INV-2901`); and it is said before anything is queued. A personal
     * conversation of the same organisation is the contrast: nothing is said of it, and a file sent
     * there goes there and nowhere else.
     */
    @Test
    fun forAnAgentOfAnOrganisationAndForItsMainConversationTheSheetSaysWhoMayReadItBeforeAnythingIsQueued() {
        val share = showAFileShare()
        val store = share.store

        // The agent's entrance.
        await("the agent to be listed") { tagged("share-target-ada") }
        audienceNotice().assertDoesNotExist()
        click("share-target-ada")
        audienceNotice().assertIsDisplayed()

        // The conversation's entrance: the same conversation, picked as itself.
        click("share-choose-conversation")
        await("the conversations to be listed") { tagged("share-target-main-for-ada") }
        audienceNotice().assertDoesNotExist()
        click("share-target-main-for-ada")
        audienceNotice().assertIsDisplayed()
        assertEquals("the notice is up before anything is queued", 0, filesWaitingIn(store, "main-for-ada"))

        // For contrast, a personal conversation of the same installation.
        click("share-choose-agent")
        click("share-choose-conversation")
        audienceNotice().assertDoesNotExist()
        click("share-target-conv_personal")
        audienceNotice().assertDoesNotExist()
        assertEquals("and nothing is queued yet", 0, filesWaitingIn(store, "main-for-ada"))

        click("share-send")
        await("the send to end") { share.sent.get() }
        assertEquals("the file went to the personal conversation", 1, filesWaitingIn(store, "conv_personal"))
        assertEquals("and nowhere else", 0, filesWaitingIn(store, "main-for-ada"))
    }

    /** What the agent's entrance says is true of where it goes: a file shared for the agent is queued in the agent's main conversation. */
    @Test
    fun aFileSharedForAnAgentOfAnOrganisationIsQueuedInTheMainConversationTheNoticeWasAbout() {
        val share = showAFileShare()
        val store = share.store

        await("the agent to be listed") { tagged("share-target-ada") }
        assertEquals("nothing is waiting to be sent yet", 0, filesWaitingIn(store, "main-for-ada"))
        click("share-target-ada")
        audienceNotice().assertIsDisplayed()
        assertEquals("the notice is up before anything is queued", 0, filesWaitingIn(store, "main-for-ada"))

        click("share-send")
        await("the send to end") { share.sent.get() }
        assertEquals("the file went to the agent's main conversation", 1, filesWaitingIn(store, "main-for-ada"))
        assertEquals("and nowhere else", 0, filesWaitingIn(store, "conv_personal"))
    }

    /** What the conversation's entrance says is true of where it goes: a file shared into the main conversation is queued there. */
    @Test
    fun aFileSharedIntoAMainConversationOfAnOrganisationIsQueuedThereAfterTheNotice() {
        val share = showAFileShare()
        val store = share.store

        await("the agent to be listed") { tagged("share-target-ada") }
        click("share-choose-conversation")
        await("the conversations to be listed") { tagged("share-target-main-for-ada") }
        assertEquals("nothing is waiting to be sent yet", 0, filesWaitingIn(store, "main-for-ada"))
        click("share-target-main-for-ada")
        audienceNotice().assertIsDisplayed()
        assertEquals("the notice is up before anything is queued", 0, filesWaitingIn(store, "main-for-ada"))

        click("share-send")
        await("the send to end") { share.sent.get() }
        assertEquals("the file went to the main conversation", 1, filesWaitingIn(store, "main-for-ada"))
        assertEquals("and nowhere else", 0, filesWaitingIn(store, "conv_personal"))
    }

    /** For contrast, a personal Mac: nobody else has access to the agent, so there is nobody to say may read it. */
    @Test
    fun onAPersonalMacTheSheetSaysNothingOfWhoElseMayReadTheAgentsMainConversation() {
        val ownMac = ShareStage.Ready(
            "org-share",
            ShareTargets.of(
                agents = listOf(AgentDesktopSummary(id = "ada", name = "Ada")),
                conversations = listOf(ConversationSummary("main-for-ada", "Ada", "ada", kind = "main")),
                startsInMainConversation = true,
                isOrganisation = false,
            ),
            ShareDraft(text = "", attachments = listOf(fixtureFile()), rejections = emptyList()),
        )
        show(stage = ownMac, locked = { false }, unlock = { false }, onSend = { _, _ -> ShareSent.GONE }, onDone = {})

        await("the agent to be listed") { tagged("share-target-ada") }
        click("share-target-ada")
        audienceNotice().assertDoesNotExist()

        click("share-choose-conversation")
        await("the conversation to be listed") { tagged("share-target-main-for-ada") }
        click("share-target-main-for-ada")
        audienceNotice().assertDoesNotExist()
    }

    @Test
    fun aSheetWhosePlacesCouldNotBeReadSaysSoAndLooksAgainWhenAsked() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tries = AtomicInteger(0)
        // As the share activity holds it: told to look again, it starts the looking over.
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                var shown by remember { mutableStateOf<ShareStage>(ShareStage.NotRead) }
                ShareIntakeSheet(
                    stage = shown,
                    locked = false,
                    onUnlock = { false },
                    onOpenApp = {},
                    onSend = { _, _ -> ShareSent.GONE },
                    onCarryAgain = { _ -> true },
                    onRetry = {
                        shown = ShareStage.Looking
                        tries.incrementAndGet()
                    },
                    onDone = {},
                )
            }
        }

        await("the sheet says the places could not be read") { textsOnScreen().any { it.contains(context.getString(R.string.share_not_read)) } }
        nothingOnScreen(context.getString(R.string.share_no_installation), "there is an installation on this phone: the person is not sent to pair again")
        click("share-try-again")

        await("the sheet looks again") { textsOnScreen().any { it.contains(context.getString(R.string.share_reading)) } }
        assertEquals("asked once", 1, tries.get())
        nothingOnScreen(context.getString(R.string.share_not_read), "and the words of what went wrong are gone")
    }

    @Test
    fun aSheetMadeAgainKeepsWhatWasPickedAndWritten() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = seededStore(learnedHowToStart = true, withConversations = true)
        val stage = read(context, store)
        // The sheet as the share activity puts it up. The phone is turned under it — the activity is
        // made again, as turning does — and the sheet is put up over the activity that is there then.
        // It has to be that way round: what the sheet holds is kept by the system, as the state of
        // the view the sheet is drawn in, and only the activity's own being made again brings it back.
        fun putUp() {
            composeRule.activity.setContent {
                MeTheme(MeAppearanceState(context.applicationContext)) {
                    ShareIntakeSheet(
                    stage = stage,
                    locked = false,
                    onUnlock = { false },
                    onOpenApp = {},
                    onSend = { _, _ -> ShareSent.GONE },
                    onCarryAgain = { _ -> true },
                    onDone = {},
                )
                }
            }
        }
        composeRule.runOnUiThread { putUp() }
        await("the places are listed") { tagged("share-target-ada") }

        click("share-target-ada")
        composeRule.onNodeWithTag("share-note").performTextInput("for tomorrow")

        composeRule.activityRule.scenario.recreate()
        composeRule.runOnUiThread { putUp() }

        await("the sheet is up again, over the activity made again") { tagged("share-target-ada") }
        composeRule.onNodeWithTag("share-target-ada").assertIsSelected()
        composeRule.onNodeWithTag("share-note").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("for tomorrow")))
    }

    @Test
    fun aSheetMadeAgainUnderItsSendStaysUnderItAndClosesOnceItHasGone() {
        val store = seededStore(learnedHowToStart = true)
        val stage = read(InstrumentationRegistry.getInstrumentation().targetContext, store)
        val sends = AtomicInteger(0)
        val dones = AtomicInteger(0)
        // The send is under way and not back yet.
        val answer = CompletableDeferred<Unit>()
        val madeAgain = SheetMadeAgain { onSend, onDone ->
            ShareIntakeSheet(
                stage = stage,
                locked = false,
                onUnlock = { false },
                onOpenApp = {},
                onSend = onSend,
                onCarryAgain = { _ -> true },
                onDone = onDone,
            )
        }
        madeAgain.putUp(onSend = { _, _ -> sends.incrementAndGet(); answer.await(); ShareSent(waiting = true) }, onDone = { dones.incrementAndGet() })
        await("the places are listed") { tagged("share-target-ada") }

        click("share-target-ada")
        click("share-send")
        await("the send is under way") { sends.get() == 1 }

        madeAgain.again()

        // Made again under its send, the sheet stays until the send says how it went. A second send
        // is not to be started meanwhile.
        await("the sheet made again is up, under its send") { tagged("share-send") }
        composeRule.onNodeWithTag("share-send").assertIsNotEnabled()
        assertEquals("and nothing closed it before the send said how it went", 0, dones.get())

        answer.complete(Unit)
        await("the sheet closes once the send has gone") { dones.get() == 1 }
        composeRule.waitForIdle()
        assertEquals("closed once, not a second time over the same send", 1, dones.get())
        assertEquals("sent once", 1, sends.get())
    }

    @Test
    fun aSheetMadeAgainUnderASendThatIsNotSentSaysSoInItAndStays() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = seededStore(learnedHowToStart = true)
        val stage = read(context, store)
        val sends = AtomicInteger(0)
        val dones = AtomicInteger(0)
        val answer = CompletableDeferred<Unit>()
        val madeAgain = SheetMadeAgain { onSend, onDone ->
            ShareIntakeSheet(
                stage = stage,
                locked = false,
                onUnlock = { false },
                onOpenApp = {},
                onSend = onSend,
                onCarryAgain = { _ -> true },
                onDone = onDone,
            )
        }
        madeAgain.putUp(
            onSend = { _, _ ->
                sends.incrementAndGet()
                // What comes of it: the place became one others can read, which the sheet had not said.
                answer.await()
                throw ShareSendException(ShareSendProblem.OTHERS_CAN_READ_NOW)
            },
            onDone = { dones.incrementAndGet() },
        )
        await("the places are listed") { tagged("share-target-ada") }

        click("share-target-ada")
        click("share-send")
        await("the send is under way") { sends.get() == 1 }

        // The phone is turned under the sheet, and the send then comes back not sent.
        madeAgain.again()
        await("the sheet made again is up, under its send") { tagged("share-send") }
        answer.complete(Unit)

        await("the sheet made again says why it was not sent") {
            textsOnScreen().any { it.contains(context.getString(R.string.share_send_problem_others_can_read_now)) }
        }
        assertEquals("the sheet is there for the person to look, and to send again — it did not close over a send that sent nothing", 0, dones.get())
        composeRule.onNodeWithTag("share-send").assertIsEnabled()
        assertEquals("sent once: the send that was not sent does not start a second one by itself", 1, sends.get())
    }

    @Test
    fun aSheetTheLockCoveredAndUncoveredKeepsWhatWasPickedAndWritten() {
        val store = seededStore(learnedHowToStart = true)
        val stage = read(InstrumentationRegistry.getInstrumentation().targetContext, store)
        val underTheLock = SheetUnderTheLock { locked, onSend, onDone ->
            ShareIntakeSheet(
                stage = stage,
                locked = locked,
                onUnlock = { false },
                onOpenApp = {},
                onSend = onSend,
                onCarryAgain = { _ -> true },
                onDone = onDone,
            )
        }
        underTheLock.putUp(onSend = { _, _ -> ShareSent.GONE }, onDone = {})
        await("the places are listed") { tagged("share-target-ada") }

        click("share-target-ada")
        composeRule.onNodeWithTag("share-note").performTextInput("for tomorrow")

        // The person leaves the app with the app lock on — it covers the sheet — and comes back and gives the credential.
        underTheLock.cover()
        await("the sheet is covered") { tagged("share-unlock") }
        underTheLock.uncover()
        await("the sheet is uncovered, with the places again") { tagged("share-target-ada") }

        composeRule.onNodeWithTag("share-target-ada").assertIsSelected()
        composeRule.onNodeWithTag("share-note").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("for tomorrow")))
    }

    @Test
    fun aSheetTheLockCoveredUnderItsSendAndUncoveredIsStillUnderItAndSendsOnce() {
        val store = seededStore(learnedHowToStart = true)
        val stage = read(InstrumentationRegistry.getInstrumentation().targetContext, store)
        val sends = AtomicInteger(0)
        val dones = AtomicInteger(0)
        // The send is under way and not back yet — it waits for the outbox, say.
        val answer = CompletableDeferred<Unit>()
        val underTheLock = SheetUnderTheLock { locked, onSend, onDone ->
            ShareIntakeSheet(
                stage = stage,
                locked = locked,
                onUnlock = { false },
                onOpenApp = {},
                onSend = onSend,
                onCarryAgain = { _ -> true },
                onDone = onDone,
            )
        }
        underTheLock.putUp(onSend = { _, _ -> sends.incrementAndGet(); answer.await(); ShareSent(waiting = true) }, onDone = { dones.incrementAndGet() })
        await("the places are listed") { tagged("share-target-ada") }

        click("share-target-ada")
        click("share-send")
        await("the send is under way") { sends.get() == 1 }

        // The person leaves the app under that send — the lock covers the sheet — and comes back and gives the credential.
        underTheLock.cover()
        await("the sheet is covered") { tagged("share-unlock") }
        underTheLock.uncover()
        await("the sheet is uncovered, with the places again") { tagged("share-target-ada") }

        // The place is picked again, as a person may in a pane made anew; a second send is not on offer while the first is going.
        click("share-target-ada")
        composeRule.onNodeWithTag("share-send").assertIsNotEnabled()
        assertEquals("and nothing more was sent", 1, sends.get())

        answer.complete(Unit)
        await("the send says it went") { dones.get() >= 1 }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("share-send").assertIsEnabled()
        assertEquals("sent once", 1, sends.get())
    }

    /**
     * A sheet put up so that the app lock can cover it and uncover it while it stays up — as when
     * the person leaves the app from under it, and comes back and gives the credential. The pane
     * with somewhere to send is gone while it is covered, and made anew when it is not.
     */
    private inner class SheetUnderTheLock(private val sheet: @Composable (locked: Boolean, onSend: suspend (ShareChoice, String) -> ShareSent, onDone: () -> Unit) -> Unit) {
        private var locked by mutableStateOf(false)
        private var onSend: suspend (ShareChoice, String) -> ShareSent = { _, _ -> ShareSent.GONE }
        private var onDone: () -> Unit = {}

        @Composable
        private fun showing() {
            sheet(locked, onSend, onDone)
        }

        fun putUp(onSend: suspend (ShareChoice, String) -> ShareSent, onDone: () -> Unit) {
            this.onSend = onSend
            this.onDone = onDone
            composeRule.runOnUiThread { composeRule.activity.setContent { showing() } }
        }

        fun cover() = composeRule.runOnUiThread { locked = true }

        fun uncover() = composeRule.runOnUiThread { locked = false }
    }

    /**
     * A sheet put up so that it can be made again with what the system kept of it — as when the
     * phone is turned under it — without the activity itself being made again: the sheet is taken
     * down, and put up anew in the same view with what it kept handed to it. No `key` is changed in
     * doing so: what is kept is kept under the keys the sheet's parts had, and a changed `key` would
     * change them.
     */
    private inner class SheetMadeAgain(private val sheet: @Composable (onSend: suspend (ShareChoice, String) -> ShareSent, onDone: () -> Unit) -> Unit) {
        private var kept: Map<String, List<Any?>>? = null
        private var registry: SaveableStateRegistry? = null
        private var up by mutableStateOf(false)
        private var onSend: suspend (ShareChoice, String) -> ShareSent = { _, _ -> ShareSent.GONE }
        private var onDone: () -> Unit = {}

        @Composable
        private fun showing() {
            val made = remember(kept) { SaveableStateRegistry(kept.orEmpty()) { true }.also { registry = it } }
            if (up) CompositionLocalProvider(LocalSaveableStateRegistry provides made) { sheet(onSend, onDone) }
        }

        fun putUp(onSend: suspend (ShareChoice, String) -> ShareSent, onDone: () -> Unit) {
            this.onSend = onSend
            this.onDone = onDone
            composeRule.runOnUiThread {
                composeRule.activity.setContent { showing() }
                up = true
            }
        }

        fun again() {
            composeRule.runOnUiThread {
                kept = requireNotNull(registry).performSave()
                up = false
            }
            composeRule.waitForIdle()
            composeRule.runOnUiThread { up = true }
        }
    }
}
