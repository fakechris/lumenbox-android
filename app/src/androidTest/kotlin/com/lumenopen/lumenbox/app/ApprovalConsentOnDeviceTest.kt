package com.lumenopen.lumenbox.app

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.ui.ConversationComposerAttachmentDrafts
import com.lumenopen.lumenbox.app.ui.ImmersiveStreamingConversationScreen
import com.lumenopen.lumenbox.app.ui.LocalKeyboardLanguage
import com.lumenopen.lumenbox.app.ui.NeedsYouInboxSection
import com.lumenopen.lumenbox.app.ui.ToolApprovalCard
import com.lumenopen.lumenbox.contract.ApprovalGrantScope
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.conversation.LiveTurnDraft
import com.lumenopen.lumenbox.conversation.messageRoleFor
import com.lumenopen.lumenbox.generated.models.ApprovalDecision
import com.lumenopen.lumenbox.generated.models.DecisionAck
import com.lumenopen.lumenbox.generated.models.InboxApproval
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.ToolApprovalDecision
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.IOException
import java.time.OffsetDateTime
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class ApprovalConsentOnDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val files = TemporaryFolder()

    @Test
    @OptIn(ExperimentalComposeUiApi::class)
    fun composingWhileStreamingKeepsStopAndApprovalAvailableAndOnlySendsTheChosenText() {
        val approval = approval().let { it.copy(wire = it.wire.copy(conversationId = "chat")) }
        val host = DecisionSyncHost(approval).apply { deliverDecision = true }
        val inbox = NeedsYouInboxCoordinator("test-org", inboxStore(), { host.transport })
        val pending = runBlocking { inbox.refreshInbox() }
        val needs = mutableStateOf(emptyList<InboxDecisionItem>())
        val online = mutableStateOf(true)
        val drafts = ConversationComposerAttachmentDrafts("test-org")
        val body = "|项目|状态|\n|---|---|\n" + (1..40).joinToString("\n") { "|任务$it|完成|" } +
            "\n\n```kotlin\nval answer = 42\n```\n\n"
        val live = mutableStateOf<LiveTurnDraft?>(LiveTurnDraft("chat", "turn", responseText = body))
        val history = mutableStateOf(emptyList<CommittedMessage>())
        val sent = mutableListOf<String>()
        var stops = 0
        lateinit var connection: InputConnection
        val interceptor = PlatformTextInputInterceptor { request, _ ->
            connection = request.createInputConnection(EditorInfo())
            awaitCancellation()
        }
        render(keyboardLanguage = { "zh" }) {
            InterceptPlatformTextInput(interceptor) {
                ImmersiveStreamingConversationScreen(
                    conversationId = "chat",
                    composerAttachmentDrafts = drafts,
                    summary = ConversationSummary("chat", "Ada", "ada", "Ada"),
                    messages = history.value,
                    pendingQuestions = emptyList(),
                    liveTurn = live.value,
                    agents = emptyList(),
                    templates = emptyList(),
                    skills = emptyList(),
                    skillStatus = null,
                    isHostReachable = online.value,
                    feedback = null,
                    load = ConversationLoad.Loaded,
                    onRetry = {},
                    onUndeliveredAction = { _, _ -> },
                    onBackToList = {},
                    onStopTurn = { stops++ },
                    onCardAction = { _, _ -> },
                    onSendPrompt = { text, _ -> sent += text },
                    onOpenDeliverableId = {},
                    onOpenQuestionInbox = {},
                    needItems = needs.value,
                    inboxCoordinator = inbox,
                    onInboxItemsChanged = { needs.value = it },
                )
            }
        }
        val input = compose.onNode(hasSetTextAction())
        val send = compose.onNodeWithContentDescription(compose.activity.getString(R.string.conversation_send))
        input.performClick()
        for (pinyin in listOf("zhong", "zhongwen")) {
            compose.runOnIdle {
                live.value = live.value!!.copy(responseText = body + pinyin.length)
                check(connection.setComposingText(pinyin, 1))
            }
            input.assertTextEquals(pinyin)
            send.assertIsNotEnabled()
        }
        send.performClick()
        compose.runOnIdle {
            assertTrue(sent.isEmpty())
            needs.value = pending
        }
        compose.onNodeWithTag("need-dock-expand").assertIsDisplayed()
        input.assertTextEquals("zhongwen")
        feedback(R.string.conversation_stop).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, stops) }
        send.assertIsNotEnabled()
        compose.runOnIdle { online.value = false }
        feedback(R.string.conversation_queue).assertIsNotEnabled().performClick()
        input.assertTextEquals("zhongwen")
        compose.runOnIdle {
            assertTrue(sent.isEmpty())
            check(connection.commitText("中文", 1))
        }
        feedback(R.string.conversation_queue).assertIsEnabled()
        compose.runOnIdle { online.value = true }
        input.assertTextEquals("中文")
        compose.onNodeWithTag("need-dock-expand").assertIsDisplayed().performClick()
        feedback(R.string.inbox_refuse).performScrollTo().performClick()
        compose.waitUntil(5000) { host.delivered == 1 }
        compose.runOnIdle {
            live.value = null
            history.value = listOf(CommittedMessage(
                id = "final", conversationId = "chat", role = messageRoleFor("agent"),
                text = body + "全部完成", createdAt = "2026-12-26T10:00:00Z", kind = "agent",
            ))
            assertTrue(sent.isEmpty())
        }
        compose.onNodeWithText("任务40", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("val answer = 42", substring = true, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("全部完成", useUnmergedTree = true).assertExists()
        input.assertTextEquals("中文")
        send.performClick()
        compose.runOnIdle { assertEquals(listOf("中文"), sent) }
    }

    /** An English keyboard marks the word being typed as composing too: Send must not wait for a space. */
    @Test
    @OptIn(ExperimentalComposeUiApi::class)
    fun aWordAnEnglishKeyboardIsStillComposingIsSentAsItReads() {
        val sent = mutableListOf<String>()
        var language = "en"
        lateinit var connection: InputConnection
        val interceptor = PlatformTextInputInterceptor { request, _ ->
            connection = request.createInputConnection(EditorInfo())
            awaitCancellation()
        }
        val drafts = ConversationComposerAttachmentDrafts("test-org")
        render(keyboardLanguage = { language }) {
            InterceptPlatformTextInput(interceptor) {
                ImmersiveStreamingConversationScreen(
                    conversationId = "chat",
                    composerAttachmentDrafts = drafts,
                    summary = ConversationSummary("chat", "Ada", "ada", "Ada"),
                    messages = emptyList(),
                    pendingQuestions = emptyList(),
                    liveTurn = null,
                    agents = emptyList(),
                    templates = emptyList(),
                    skills = emptyList(),
                    skillStatus = null,
                    isHostReachable = true,
                    feedback = null,
                    load = ConversationLoad.Loaded,
                    onRetry = {},
                    onUndeliveredAction = { _, _ -> },
                    onBackToList = {},
                    onStopTurn = {},
                    onCardAction = { _, _ -> },
                    onSendPrompt = { text, _ -> sent += text },
                    onOpenDeliverableId = {},
                    onOpenQuestionInbox = {},
                )
            }
        }
        val input = compose.onNode(hasSetTextAction())
        val send = compose.onNodeWithContentDescription(compose.activity.getString(R.string.conversation_send))
        input.performClick()
        compose.runOnIdle { check(connection.setComposingText("yes", 1)) }
        input.assertTextEquals("yes")
        send.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("yes"), sent) }
        send.assertIsNotEnabled()

        // The keyboard turns Chinese under a word already begun: the tap asks again, and so does the next key.
        compose.runOnIdle { check(connection.setComposingText("n", 1)) }
        send.assertIsEnabled()
        language = "zh"
        send.performClick()
        compose.runOnIdle { assertEquals(listOf("yes"), sent) }
        compose.runOnIdle { check(connection.setComposingText("ni", 1)) }
        send.assertIsNotEnabled()
        input.assertTextEquals("ni")
    }

    @Test
    fun secondPhoneShowsRemoteDenialDespiteAStalePage() {
        val item = approval().let { it.copy(wire = it.wire.copy(
            agentName = "Nova", conversationId = "chat", ifIgnored = "Nothing will be written.",
        )) }
        val posts = CopyOnWriteArrayList<String>()
        val transport = ApiTransport { request ->
            val body = when {
                request.method == "POST" -> {
                    posts += request.path
                    """{"id":"test","outcome":"denied","at":"2026-11-28T10:00:00Z"}"""
                }
                request.path.startsWith("/api/v1/inbox/receipts") -> {
                    check(posts.size == 1)
                    """{"items":[{"id":"rc","itemId":"approval:test","kind":"approval","outcome":"denied",
                        "at":"2026-11-28T10:00:00Z","by":{"kind":"person","door":"phone","name":"Morgan"}}],
                        "durableSeq":2,"hasMore":false,"reset":false}"""
                }
                else -> LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(listOf(item.wire)))
            }
            TransportResponse(200, emptyMap(), body.encodeToByteArray())
        }
        val first = NeedsYouInboxCoordinator("test-org", inboxStore(), { transport })
        val second = NeedsYouInboxCoordinator("test-org", inboxStore(), { transport })
        val secondItems = mutableStateOf(runBlocking { second.refreshInbox() })
        val firstItems = mutableStateOf(runBlocking { first.refreshInbox() })
        val otherPhone = mutableStateOf(false)
        render {
            val items = if (otherPhone.value) secondItems else firstItems
            Column(Modifier.verticalScroll(rememberScrollState())) {
                NeedsYouInboxSection(items.value, true, coordinator = if (otherPhone.value) second else first,
                    onItemsChanged = { items.value = it })
            }
        }
        compose.onNodeWithText("Test · Nova", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Nothing will be written.", substring = true).performScrollTo().assertIsDisplayed()
        feedback(R.string.inbox_refuse).performScrollTo().performClick()
        compose.runOnIdle { otherPhone.value = true }
        repeat(2) {
            feedback(R.string.inbox_sync).performScrollTo().performClick()
            feedback(R.string.inbox_allow_once).assertDoesNotExist()
            compose.onNodeWithText(compose.activity.getString(R.string.approval_notice, item.description,
                compose.activity.getString(R.string.parity_status_denied)), substring = true).assertIsDisplayed()
            compose.onNodeWithText("Morgan", substring = true).assertIsDisplayed()
        }
        assertEquals(listOf("/api/v1/approvals/test"), posts.toList())
    }

    @Test
    fun dockAndInboxDisableTheSamePendingDecision() {
        val item = approval()
        val release = CompletableDeferred<Unit>()
        val coordinator = NeedsYouInboxCoordinator("test-org", inboxStore(), {
            ApiTransport {
                release.await()
                TransportResponse(200)
            }
        })
        val dock = mutableStateOf(false)
        render {
            Column {
                if (dock.value) {
                    com.lumenopen.lumenbox.app.ui.ConversationNeedDock(
                        item = item, layout = com.lumenopen.lumenbox.inbox.NeedDockLayout.resolve(1, true, false),
                        opened = true, onOpenedChange = {}, isOnline = true, coordinator = coordinator,
                        onItemsChanged = {}, onSeeInNeedsYou = {}, onRequestKeyboardDown = {},
                    )
                } else {
                    NeedsYouInboxSection(listOf(item), true, coordinator = coordinator, onItemsChanged = {})
                }
            }
        }
        feedback(R.string.inbox_refuse).performClick()
        feedback(R.string.inbox_allow_once).assertIsNotEnabled()
        compose.runOnIdle { dock.value = true }
        feedback(R.string.inbox_allow_once).assertIsNotEnabled()
        release.complete(Unit)
    }

    @Test
    fun inboxExplainsScopeBeforeSendingARepeatApproval() {
        val posts = CopyOnWriteArrayList<ApprovalDecision>()
        val transport = ApiTransport { request ->
            check(request.method == "POST" && request.path == "/api/v1/approvals/test")
            posts += LumenBoxJson.default.decodeFromString(ApprovalDecision.serializer(), request.body!!.decodeToString())
            val ack = DecisionAck(id = "test", outcome = "allowed", at = OffsetDateTime.now())
            TransportResponse(200, emptyMap(), LumenBoxJson.default.encodeToString(DecisionAck.serializer(), ack).encodeToByteArray())
        }
        val coordinator = NeedsYouInboxCoordinator("test-org", inboxStore(), transportProvider = { transport })
        val approval = approval()
        render {
            NeedsYouInboxSection(listOf(approval), isOnline = true, coordinator = coordinator, onItemsChanged = {})
        }

        repeatApproval().performClick()
        assertScopeExplanation()
        assertTrue(posts.isEmpty())

        cancel().performClick()
        confirmRepeatApproval().assertDoesNotExist()
        assertTrue(posts.isEmpty())

        repeatApproval().performClick()
        confirmRepeatApproval().performClick()
        compose.waitUntil(timeoutMillis = 5_000) { posts.isNotEmpty() }
        assertEquals(listOf(ApprovalDecision(decision = "allow", scope = "session")), posts.toList())
    }

    @Test
    fun inboxSyncRemovesAnOldActionFailureOnlyWhenTheDecisionIsNoLongerPending() {
        val host = renderDecisionSyncInbox()
        text("Refuse", "拒绝").performClick()
        feedback(R.string.inbox_action_failed).assertIsDisplayed()

        text("Sync", "同步").performClick()
        feedback(R.string.inbox_action_failed).assertIsDisplayed()
        compose.onNodeWithTag("inbox-row-approval:test").assertIsDisplayed()

        host.deliverDecision = true
        text("Sync", "同步").performClick()
        feedback(R.string.inbox_action_failed).assertDoesNotExist()
        compose.onNodeWithTag("inbox-row-approval:test").assertDoesNotExist()
        assertEquals(1, host.delivered)
    }

    @Test
    fun inboxSyncStillShowsAFailedRefresh() {
        val host = renderDecisionSyncInbox()
        text("Refuse", "拒绝").performClick()
        feedback(R.string.inbox_action_failed).assertIsDisplayed()

        host.failRefresh = true
        text("Sync", "同步").performClick()
        feedback(R.string.inbox_problem_sync_failed).assertIsDisplayed()
        compose.onNodeWithTag("inbox-row-approval:test").assertIsDisplayed()
    }

    @Test
    fun inboxSyncDoesNotHideAnExplicitServerRefusal() {
        val host = renderDecisionSyncInbox()
        host.refuseDecision = true
        text("Refuse", "拒绝").performClick()
        val refusal = compose.onNodeWithText("Fixture refusal", substring = true)
        refusal.assertIsDisplayed()

        host.pending = false
        text("Sync", "同步").performClick()
        compose.onNodeWithTag("inbox-row-approval:test").assertDoesNotExist()
        refusal.assertIsDisplayed()
    }

    @Test
    fun highlightedApprovalIsBroughtIntoViewFromAScrolledInbox() {
        val store = InstallationStore(InMemoryKeyStoreVault(), files.newFolder())
        val coordinator = NeedsYouInboxCoordinator("test-org", store, transportProvider = { null })
        val items = (1..15).map { index ->
            InboxDecisionItem.ToolApproval(approval().wire.copy(id = "approval:$index"))
        }
        val highlight = mutableStateOf<String?>(null)
        render {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                NeedsYouInboxSection(
                    items,
                    isOnline = true,
                    coordinator = coordinator,
                    highlightedInboxId = highlight.value,
                    onItemsChanged = {},
                )
            }
        }

        val target = compose.onNodeWithTag("inbox-row-approval:1")
        target.performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("inbox-row-approval:15").performScrollTo()
        target.assertIsNotDisplayed()

        compose.runOnIdle { highlight.value = "approval:1" }
        target.assertIsDisplayed()
    }

    @Test
    fun conversationCardExplainsTheSameScopeBeforeConfirming() {
        val decisions = mutableListOf<ToolApprovalDecision>()
        val approval = approval()
        render {
            ToolApprovalCard(approval, busy = false, onDecision = { decisions += it })
        }

        repeatApproval().performClick()
        assertScopeExplanation()
        compose.runOnIdle { assertTrue(decisions.isEmpty()) }
        cancel().performClick()
        confirmRepeatApproval().assertDoesNotExist()
        compose.runOnIdle { assertTrue(decisions.isEmpty()) }
        repeatApproval().performClick()
        confirmRepeatApproval().performClick()
        compose.runOnIdle { assertEquals(listOf(ToolApprovalDecision.Allow(ApprovalGrantScope.SESSION)), decisions) }
    }

    @Test
    fun onceOnlyDoesNotGainARepeatOptionAndTheNarrowActionsStayDirect() {
        val decisions = mutableListOf<ToolApprovalDecision>()
        val approval = approval(scopes = listOf("once"))
        render {
            ToolApprovalCard(approval, busy = false, onDecision = { decisions += it })
        }

        repeatApproval().assertDoesNotExist()
        text("Allow once", "允许一次").performClick()
        text("Refuse", "拒绝").performClick()
        compose.runOnIdle {
            assertEquals(listOf(ToolApprovalDecision.Allow(ApprovalGrantScope.ONCE), ToolApprovalDecision.Deny()), decisions)
        }
    }

    private fun repeatApproval() = text("Allow repeats…", "允许重复执行…")
    private fun confirmRepeatApproval() = text("Allow repeats", "允许重复执行")
    private fun cancel() = text("Cancel", "取消")

    private fun assertScopeExplanation() {
        assertReadable(
            "repeat the same action without asking again, even in another chat",
            "重复执行同一操作，无需再次询问，即使换到另一个对话",
        )
        assertReadable(
            "Closing the chat or the app does not end this permission. It ends when the approval service restarts.",
            "关闭对话或应用不会结束这项授权。审批服务重启后，授权才会失效。",
        )
    }

    private fun assertReadable(english: String, chinese: String) {
        text(english, chinese, substring = true).performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(action(layouts))
                assertFalse("The repeat approval explanation is clipped", layouts.single().hasVisualOverflow)
            }
    }

    private fun text(english: String, chinese: String, substring: Boolean = false) =
        compose.onNodeWithText(if (language() == "zh") chinese else english, substring = substring)

    private fun language() = InstrumentationRegistry.getArguments().getString("expectedLanguage")
        ?: compose.activity.resources.configuration.locales[0].language

    private fun render(keyboardLanguage: () -> String? = { null }, content: @Composable () -> Unit) {
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalKeyboardLanguage provides { keyboardLanguage() }) { content() }
                }
            }
        }
    }

    private fun inboxStore() = InstallationStore(InMemoryKeyStoreVault(), files.newFolder()).also {
        it.addConnection(
            InstallationConnection(
                id = "test-org",
                connId = "test-device",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Test",
                serverOriginOrRelayUrl = "https://approval.example.invalid",
            ),
        )
    }

    private fun feedback(resource: Int) = compose.onNodeWithText(compose.activity.getString(resource))

    private fun renderDecisionSyncInbox(): DecisionSyncHost {
        val approval = approval()
        val host = DecisionSyncHost(approval)
        val coordinator = NeedsYouInboxCoordinator("test-org", inboxStore(), transportProvider = { host.transport })
        val items = mutableStateOf(runBlocking { coordinator.refreshInbox() })
        render {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                NeedsYouInboxSection(
                    items.value,
                    isOnline = true,
                    coordinator = coordinator,
                    onItemsChanged = { items.value = it },
                )
            }
        }
        return host
    }

    private class DecisionSyncHost(approval: InboxDecisionItem.ToolApproval) {
        @Volatile var pending = true
        @Volatile var deliverDecision = false
        @Volatile var failRefresh = false
        @Volatile var refuseDecision = false
        @Volatile var delivered = 0

        val transport = ApiTransport { request ->
            when (request.method) {
                "GET" -> {
                    if (failRefresh) throw IOException("Fixture refresh offline")
                    val page = InboxPage(items = if (pending) listOf(approval.wire) else emptyList())
                    TransportResponse(200, emptyMap(), LumenBoxJson.default.encodeToString(InboxPage.serializer(), page).encodeToByteArray())
                }
                "POST" -> {
                    check(request.path == "/api/v1/approvals/test")
                    check(LumenBoxJson.default.decodeFromString(ApprovalDecision.serializer(), request.body!!.decodeToString()).decision == "deny")
                    if (refuseDecision) {
                        TransportResponse(403, emptyMap(), """{"code":"fixture-refused","error":"Fixture refusal"}""".encodeToByteArray())
                    } else {
                        if (!deliverDecision) throw IOException("Fixture decision offline")
                        pending = false
                        delivered += 1
                        TransportResponse(200, emptyMap(), ByteArray(0))
                    }
                }
                else -> error("Unexpected request: ${request.method}")
            }
        }
    }

    private fun approval(scopes: List<String> = listOf("once", "session")) =
        InboxDecisionItem.ToolApproval(
            InboxItem(
                id = "approval:test",
                kind = "approval",
                title = "Write a file",
                detail = "",
                decision = true,
                actions = listOf("allow", "deny"),
                stepUpRequired = false,
                approval = InboxApproval(id = "test", description = "Write to consent-test.txt", scopes = scopes, requestedAt = OffsetDateTime.now()),
            ),
        )
}
