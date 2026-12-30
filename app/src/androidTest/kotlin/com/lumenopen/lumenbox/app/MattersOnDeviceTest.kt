package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.InstallationContext
import com.lumenopen.lumenbox.app.ui.InstallationPane
import com.lumenopen.lumenbox.app.ui.MattersSegment
import com.lumenopen.lumenbox.app.ui.NeedsYouInboxSection
import com.lumenopen.lumenbox.app.ui.SegmentSelectorRow
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.desktop.ReadOnlyDesktopSessionCoordinator
import com.lumenopen.lumenbox.generated.models.AgentPage
import com.lumenopen.lumenbox.generated.models.ApprovalDecision
import com.lumenopen.lumenbox.generated.models.ConversationPage
import com.lumenopen.lumenbox.generated.models.InboxApproval
import com.lumenopen.lumenbox.generated.models.InboxDraft
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.generated.models.Work
import com.lumenopen.lumenbox.generated.models.WorkChange
import com.lumenopen.lumenbox.generated.models.WorkChangePage
import com.lumenopen.lumenbox.generated.models.WorkPage
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.ReconnectedInbox
import com.lumenopen.lumenbox.push.LumenBoxDeepLinkRouter
import com.lumenopen.lumenbox.push.OpenDeepLinkTarget
import com.lumenopen.lumenbox.relay.TransportPathMode
import com.lumenopen.lumenbox.roster.NeedsYouEntry
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationPresence
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ConnectException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.OffsetDateTime
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 「事」 on a device (`INV-2762`): 需要你 grouped into the Mac's five groups, with a row read-only
 * when its item offers nothing and one of an unknown kind shown by its own words; a question
 * answered in the row itself; the 任务 list filtered 欠我的 and 全部, opening the task's detail
 * with its breakdown and history; the decision 算完成 sent as `decision: done`; and a server's
 * refusal (`decision-refused`) shown word for word. The store is seeded and a transport answers as
 * the contract says, exactly as `RosterOnDeviceTest` does. Nothing here reads a word of the
 * interface in any one language — the fixtures' own words and the test tags only — and nothing
 * low in the scrolling 事 page is asserted on without being scrolled to first, so the test holds
 * on a screen as short as CI's (411×731 dp).
 */
@RunWith(AndroidJUnit4::class)
class MattersOnDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    /** What the transport was asked to send, in order, for the assertions to read. */
    private val posts = CopyOnWriteArrayList<Pair<String, String>>()

    private fun seededPane(
        inbox: List<InboxItem>,
        work: List<Work>,
        workById: (String) -> Work? = { null },
        history: List<WorkChange> = emptyList(),
        wakeTarget: MutableState<OpenDeepLinkTarget?>? = null,
        elsewhere: List<InboxItem> = emptyList(),
        onOpenNeedsYouEntry: (NeedsYouEntry) -> Unit = {},
        notificationAnswer: (TransportRequest) -> TransportResponse = { TransportResponse(404) },
        postAnswer: (TransportRequest) -> TransportResponse,
    ): Pair<InstallationStore, NeedsYouInboxCoordinator> {
        val tmpDir = Files.createTempDirectory("lumenbox-matters").toFile()
        val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
        store.addConnection(
            InstallationConnection(
                id = "org-matters",
                connId = "c_matters",
                kind = if (wakeTarget != null) InstallationConnection.Kind.PERSONAL_MAC else InstallationConnection.Kind.ORGANISATION,
                displayName = "Matters Corp",
                serverOriginOrRelayUrl = "https://matters.lumenbox.example",
            ),
        )
        // The sessions would have: the host reachable, so the box and the badge count what waits.
        store.updatePresence("org-matters", InstallationPresence.OnlineDirect)
        val transport = ApiTransport { request ->
            when {
                request.method == "GET" && request.path.startsWith("/api/v1/notifications/") -> notificationAnswer(request)
                request.method == "GET" && request.path.startsWith("/api/v1/inbox") -> TransportResponse(
                    200,
                    mapOf("etag" to "\"etag-matters\""),
                    LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(items = inbox))
                        .toByteArray(StandardCharsets.UTF_8),
                )
                request.method == "POST" -> postAnswer(request)
                request.method == "GET" && request.path.startsWith("/api/v1/work/") && request.path.contains("/history") ->
                    TransportResponse(
                        200,
                        emptyMap(),
                        LumenBoxJson.default.encodeToString(WorkChangePage.serializer(), WorkChangePage(items = history))
                            .toByteArray(StandardCharsets.UTF_8),
                    )
                request.method == "GET" && request.path.startsWith("/api/v1/work/") -> {
                    val id = request.path.removePrefix("/api/v1/work/")
                    val one = workById(id)
                    if (one != null) {
                        TransportResponse(
                            200,
                            emptyMap(),
                            LumenBoxJson.default.encodeToString(Work.serializer(), one)
                                .toByteArray(StandardCharsets.UTF_8),
                        )
                    } else {
                        TransportResponse(404)
                    }
                }
                request.method == "GET" && request.path.startsWith("/api/v1/work") -> TransportResponse(
                    200,
                    emptyMap(),
                    LumenBoxJson.default.encodeToString(WorkPage.serializer(), WorkPage(items = work))
                        .toByteArray(StandardCharsets.UTF_8),
                )
                request.path.startsWith("/api/v1/agents") -> TransportResponse(
                    200,
                    emptyMap(),
                    LumenBoxJson.default.encodeToString(AgentPage.serializer(), AgentPage(items = emptyList()))
                        .toByteArray(StandardCharsets.UTF_8),
                )
                request.path.startsWith("/api/v1/conversations") -> TransportResponse(
                    200,
                    emptyMap(),
                    LumenBoxJson.default.encodeToString(ConversationPage.serializer(), ConversationPage(items = emptyList()))
                        .toByteArray(StandardCharsets.UTF_8),
                )
                // The board (the columns the task list stands above), and everything else the pane
                // reads on its way: empty and answered, so one 404 does not abort the others.
                request.path.startsWith("/api/v1/board") -> TransportResponse(
                    200,
                    emptyMap(),
                    "{\"columns\":[]}".toByteArray(StandardCharsets.UTF_8),
                )
                request.method == "GET" -> TransportResponse(200, emptyMap(), "{}".toByteArray(StandardCharsets.UTF_8))
                else -> TransportResponse(404)
            }
        }
        val inboxCoordinator = NeedsYouInboxCoordinator(
            connectionId = "org-matters",
            store = store,
            transportProvider = { transport },
        )
        val conversationCoordinator = ConversationAndBoardCoordinator(
            connectionId = "org-matters",
            store = store,
            transportProvider = { transport },
        )
        val lightManagementCoordinator = LightManagementCoordinator(
            connectionId = "org-matters",
            store = store,
            transportProvider = { transport },
        )
        val desktopCoordinator = ReadOnlyDesktopSessionCoordinator(
            connectionId = "org-matters",
            store = store,
            transportProvider = { transport },
            streamOpenerProvider = { null },
        )
        runBlocking { inboxCoordinator.refreshInbox() }
        if (elsewhere.isNotEmpty()) seedAnotherInstallation(store, elsewhere)

        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                MaterialTheme {
                    val projections by store.projections.collectAsState()
                    InstallationPane(
                        installationId = "org-matters",
                        installationName = "Matters Corp",
                        store = store,
                        projections = projections,
                        installation = InstallationContext.PersonalMac(
                            state = PersonalMacSessionState.Online(
                                installationId = "org-matters",
                                displayName = "Matters Corp",
                                deviceId = "dev-test",
                                mode = TransportPathMode.DIRECT,
                                selectedUrl = "https://matters.lumenbox.example",
                                scopes = emptyList(),
                                connectedAt = OffsetDateTime.now().toString(),
                            ),
                            pendingOfflineActions = 0,
                            pairedDevices = emptyList(),
                            onReconnect = {},
                            onRefreshDevices = {},
                            onRevokeDevice = {},
                            onUnpairMac = {},
                            notificationTransport = if (wakeTarget == null) null else { conn ->
                                transport.takeIf { conn.connId == "c_matters" }
                            },
                        ),
                        inboxCoordinator = inboxCoordinator,
                        conversationCoordinator = conversationCoordinator,
                        lightManagementCoordinator = lightManagementCoordinator,
                        desktopCoordinator = desktopCoordinator,
                        pushSyncCoordinator = null,
                        routedOpenTarget = wakeTarget?.value,
                        onConsumeRoutedOpenTarget = { wakeTarget?.value = null },
                        onImmersiveConversationChanged = {},
                        onOpenNeedsYouEntry = onOpenNeedsYouEntry,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        return store to inboxCoordinator
    }

    @Test
    fun personalNotificationOpensOnlyTheCurrentApprovalForItsSequence() {
        fun approval(id: String, title: String) = InboxItem(
            id = id,
            kind = "approval",
            title = title,
            detail = "Disposable approval",
            decision = true,
            actions = listOf("allow", "deny"),
            stepUpRequired = false,
        )
        fun target(seq: Long): OpenDeepLinkTarget = LumenBoxDeepLinkRouter.parseOpenUri(
            LumenBoxDeepLinkRouter.buildNotificationOpenUri("c_matters", seq, inboxId = "approval:another"),
        )!!
        val open = mutableStateOf<OpenDeepLinkTarget?>(target(73))
        val reads = CopyOnWriteArrayList<String>()
        seededPane(
            inbox = listOf(approval("approval:another", "Different pending item"), approval("approval:exact", "Matching pending item")),
            work = emptyList(),
            wakeTarget = open,
            notificationAnswer = { request ->
                reads += request.path
                if (request.path.endsWith("/73")) TransportResponse(
                    200,
                    body = """{"seq":73,"kind":"approval","itemId":"approval:exact","title":"Matching pending item","body":"Fixture","at":"2026-11-28T10:00:00Z"}""".encodeToByteArray(),
                ) else TransportResponse(404)
            },
            postAnswer = { TransportResponse(404) },
        )
        val exact = composeRule.activity.getString(R.string.inbox_deeplink_chip, "approval:exact")
        val another = composeRule.activity.getString(R.string.inbox_deeplink_chip, "approval:another")
        composeRule.onNodeWithText(exact).assertExists()
        composeRule.onNodeWithText(another).assertDoesNotExist()

        composeRule.runOnIdle { open.value = target(74) }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.inbox_push_item_unavailable)).assertExists()
        composeRule.onNodeWithText(exact).assertDoesNotExist()
        composeRule.onNodeWithText(another).assertDoesNotExist()
        org.junit.Assert.assertEquals(listOf("/api/v1/notifications/73", "/api/v1/notifications/74"), reads)
    }

    /** A second installation on this phone, reached, with its inbox as this phone last read it. */
    private fun seedAnotherInstallation(store: InstallationStore, inbox: List<InboxItem>) {
        store.addConnection(
            InstallationConnection(
                id = "org-other",
                connId = "c_other",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Other Corp",
                serverOriginOrRelayUrl = "https://other.lumenbox.example",
            ),
        )
        store.updatePresence("org-other", InstallationPresence.OnlineDirect)
        val page = LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(items = inbox))
        val other = NeedsYouInboxCoordinator(
            connectionId = "org-other",
            store = store,
            transportProvider = { ApiTransport { TransportResponse(200, emptyMap(), page.toByteArray(StandardCharsets.UTF_8)) } },
        )
        runBlocking { other.refreshInbox() }
    }

    @Test
    fun whatWaitsOnAnotherInstallationIsListedAndOpensThere() {
        val opened = CopyOnWriteArrayList<NeedsYouEntry>()
        seededPane(
            inbox = emptyList(),
            work = emptyList(),
            elsewhere = listOf(
                InboxItem(
                    id = "question:other", kind = "question", title = "Which cover?", detail = "Blue or green",
                    decision = true, actions = listOf("answer"), stepUpRequired = false,
                ),
            ),
            onOpenNeedsYouEntry = { opened += it },
            postAnswer = { TransportResponse(404) },
        )
        openMattersSegment()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.inbox_empty)).assertDoesNotExist()
        composeRule.onNodeWithTag("needs-you-elsewhere-org-other").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("needs-you-elsewhere-row-question:other").performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(listOf("org-other" to "question:other"), opened.map { it.installationId to it.item.id }) }

        // Back from another tab is the first tab, not the way out of the app.
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.onNodeWithTag("shell-tab-conversations").assertIsSelected()
        composeRule.runOnIdle { assertTrue(!composeRule.activity.isFinishing) }
        composeRule.onNodeWithTag("roster-open-directory").performScrollTo().performClick()
        composeRule.onNodeWithTag("directory-back").assertIsDisplayed()
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.onNodeWithTag("roster-open-directory").assertExists()
    }

    private fun ackPost(request: TransportRequest): TransportResponse {
        posts.add(request.path to request.body?.toString(StandardCharsets.UTF_8).orEmpty())
        return TransportResponse(200, emptyMap(), "{}".toByteArray(StandardCharsets.UTF_8))
    }

    @Test
    fun workNotificationOpensTheAuthoritativeTaskOrExplainsTheBoardFallback() {
        fun target(seq: Long) = LumenBoxDeepLinkRouter.parseOpenUri(
            LumenBoxDeepLinkRouter.buildNotificationOpenUri("c_matters", seq, workId = "hint"),
        )
        val open = mutableStateOf(target(90))
        val work = Work(
            id = "actual", title = "The completed task", state = "done", topLevelId = "actual",
            waitsOnMe = false, deliverableIds = emptyList(),
            createdAt = OffsetDateTime.now(), updatedAt = OffsetDateTime.now(),
        )
        seededPane(
            inbox = emptyList(),
            work = emptyList(),
            workById = { work.takeIf { row -> row.id == it } },
            wakeTarget = open,
            notificationAnswer = { request ->
                val found = request.path.endsWith("/90")
                val seq = if (found) 90 else 91
                val id = if (found) "actual" else "deleted"
                TransportResponse(
                    200,
                    body = """{"seq":$seq,"kind":"work","itemId":"$id","title":"Completed task","body":"Fixture","at":"2026-11-28T10:00:00Z"}""".encodeToByteArray(),
                )
            },
            postAnswer = { TransportResponse(404) },
        )
        composeRule.onNodeWithTag("task-detail").assertExists()
        composeRule.onNodeWithText(work.title).assertExists()
        composeRule.runOnIdle { open.value = target(91) }
        composeRule.onNodeWithTag("task-detail").assertDoesNotExist()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.board_push_task_unavailable)).assertExists()
    }

    private fun openMattersSegment() {
        composeRule.onNodeWithTag("shell-tab-matters").performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun mattersTabsShowTheirFullLabelsOnOneLineAt320Dp() {
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                MaterialTheme {
                    Box(Modifier.width(288.dp)) {
                        SegmentSelectorRow(selected = MattersSegment.BOARD_DELIVERABLES, onSelect = {})
                    }
                }
            }
        }
        for (segment in MattersSegment.entries) {
            val label = composeRule.activity.getString(segment.label)
            composeRule.onNodeWithText(label, useUnmergedTree = true)
                .assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
                    val layouts = mutableListOf<TextLayoutResult>()
                    assertTrue(action(layouts))
                    assertEquals(1, layouts.single().lineCount)
                    assertEquals(label.length, layouts.single().getLineEnd(0, visibleEnd = true))
                }
        }
    }

    @Test
    fun theFiveGroupsStandARowWithoutActionsIsReadOnlyAnUnknownKindShowsItsOwnWordsAndAQuestionIsAnsweredInTheRow() {
        val now = OffsetDateTime.now()
        val inbox = listOf(
            // 等你回答: a question with no conversation and no task, so it is answered in the row.
            InboxItem(
                id = "question:q_1",
                kind = "question",
                title = "Which region?",
                detail = "One word is enough.",
                decision = true,
                actions = listOf("answer"),
                stepUpRequired = false,
                deadline = now.plusHours(2),
            ),
            // 等你批准: a thing that waits in a conversation. Its `detail` is blank: what it asks
            // consent for is the action as it will run, and the row must still say it.
            InboxItem(
                id = "approval:ap_1",
                kind = "approval",
                title = "Run shell command",
                detail = "",
                decision = true,
                actions = listOf("allow", "deny"),
                stepUpRequired = false,
                conversationId = "conv-a",
                approval = InboxApproval(
                    id = "ap_1",
                    description = "Run: rm -rf build",
                    scopes = listOf("once", "session"),
                    requestedAt = now,
                ),
            ),
            // The same group: a draft to be sent, which says where, to whom and what before it asks.
            InboxItem(
                id = "outbox:ob_1",
                kind = "outbox",
                title = "Send a message",
                detail = "A message waits to be sent.",
                decision = true,
                actions = listOf("approve", "reject"),
                stepUpRequired = false,
                conversationId = "conv-a",
                draft = InboxDraft(kind = "feishu", target = "ops-team", body = "Deploy at 3?", why = "The release is ready."),
            ),
            // 待验收: only about work, so its landing is the task's detail.
            InboxItem(
                id = "review:rv_1",
                kind = "review",
                title = "Accept the plan",
                detail = "A result waits to be accepted.",
                decision = true,
                actions = listOf("done"),
                stepUpRequired = false,
                workId = "w-rv",
            ),
            // 卡住了.
            InboxItem(
                id = "exception:ex_1",
                kind = "exception",
                title = "Nightly run failed",
                detail = "The run stopped and wants a person.",
                decision = true,
                actions = listOf("put-off", "stop"),
                stepUpRequired = false,
                workId = "w-ex",
            ),
            // 其他需要处理的: a notice — it offers nothing, whatever its actions say.
            InboxItem(
                id = "flagged:fl_1",
                kind = "flagged",
                title = "Flagged note",
                detail = "Something was flagged for you to know.",
                decision = false,
                actions = listOf("answer"),
                stepUpRequired = false,
            ),
            // The same group, and a kind this phone does not know.
            InboxItem(
                id = "solar-flare:sf_1",
                kind = "solar-flare",
                title = "Unknown kind item",
                detail = "A kind this phone was not built with.",
                decision = true,
                actions = emptyList(),
                stepUpRequired = false,
            ),
        )
        seededPane(inbox = inbox, work = emptyList(), postAnswer = ::ackPost)
        openMattersSegment()

        // The five group headers stand, in the Mac's order.
        composeRule.onNodeWithTag("inbox-group-answer").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("inbox-group-approve").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("inbox-group-review").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("inbox-group-stuck").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("inbox-group-other").performScrollTo().assertIsDisplayed()

        // An approval whose `detail` is blank still says what it asks consent for.
        composeRule.onNodeWithTag("inbox-row-detail-approval:ap_1", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Run: rm -rf build", useUnmergedTree = true).assertIsDisplayed()
        // A draft to be confirmed says where, to whom and what before it asks.
        composeRule.onNodeWithTag("inbox-row-outbox-body-outbox:ob_1", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Deploy at 3?", useUnmergedTree = true).assertIsDisplayed()

        // A notice and a kind the phone does not know stand read-only: their detail is there, and
        // nothing to press is offered.
        composeRule.onNodeWithTag("inbox-row-flagged:fl_1", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("inbox-row-detail-flagged:fl_1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithTag("inbox-row-actions-flagged:fl_1", useUnmergedTree = true)
            .assertCountEquals(0)
        composeRule.onNodeWithTag("inbox-row-solar-flare:sf_1", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("inbox-row-detail-solar-flare:sf_1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithTag("inbox-row-actions-solar-flare:sf_1", useUnmergedTree = true)
            .assertCountEquals(0)

        // A question with nowhere else to go is answered in the row itself, at
        // `POST /api/v1/inbox/{id}/answer`. The words go into the field as a real input; the
        // submit button is then pressed through its own `OnClick` action rather than by an
        // injected touch, because the keyboard that the focused field keeps bringing back sits
        // over the page and can swallow an injected tap mid-layout. The handler is the button's
        // own either way.
        composeRule.onNodeWithTag("inbox-row-answer-question:q_1", useUnmergedTree = true)
            .performScrollTo().performTextInput("staging")
        composeRule.onNodeWithTag("inbox-row-answer-submit-question:q_1", useUnmergedTree = true)
            .performScrollTo().fetchSemanticsNode().config[SemanticsActions.OnClick]?.action?.invoke()
        // The id is URL-encoded in the path (`question%3Aq_1`), so the shape is matched, not the id.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            posts.any {
                it.first.startsWith("/api/v1/inbox/") && it.first.endsWith("/answer") &&
                    it.second.contains("staging")
            }
        }
    }

    @Test
    fun theTaskListFiltersByOwesMeAndByAllAndARowOpensTheDetailWithBreakdownHistoryAndADoneDecision() {
        val now = OffsetDateTime.now()
        val w1 = Work(
            id = "w-1",
            title = "Write the plan",
            state = "review",
            topLevelId = "w-1",
            waitsOnMe = true,
            deliverableIds = emptyList(),
            createdAt = now.minusDays(3),
            updatedAt = now,
            agentId = "agent-1",
            agentName = "Nova",
            waitKind = "review",
            description = "Plan the move.",
            summary = "The plan is drafted.",
        )
        val w2 = Work(
            id = "w-2",
            title = "Draft outline",
            state = "doing",
            topLevelId = "w-1",
            waitsOnMe = false,
            deliverableIds = emptyList(),
            createdAt = now.minusDays(2),
            updatedAt = now,
            parentId = "w-1",
            agentId = "agent-1",
            agentName = "Nova",
        )
        val wAll = Work(
            id = "w-all",
            title = "Everything else",
            state = "doing",
            topLevelId = "w-all",
            waitsOnMe = false,
            deliverableIds = emptyList(),
            createdAt = now.minusDays(1),
            updatedAt = now,
            agentId = "agent-2",
            agentName = "Ora",
        )
        val history = listOf(
            WorkChange(
                at = now.minusDays(3),
                byKind = "person",
                byName = "Dee",
                state = "open",
                note = "created by rule",
            ),
            WorkChange(
                at = now.minusDays(1),
                byKind = "agent",
                byName = "Writer",
                state = "review",
                note = "delivered the plan",
            ),
        )
        seededPane(
            inbox = listOf(
                InboxItem(
                    id = "review:w-1", kind = "review", title = w1.title, detail = "",
                    decision = true, actions = listOf("done"), stepUpRequired = false, workId = w1.id,
                ),
            ),
            work = listOf(w1, w2, wAll),
            workById = { id -> when (id) { "w-1" -> w1; else -> null } },
            history = history,
            postAnswer = ::ackPost,
        )
        openMattersSegment()

        // 欠我的 is the default: what waits on the person, not what an agent is merely doing.
        composeRule.onNodeWithTag("matters-segment-tasks").performClick()
        composeRule.onNodeWithTag("task-filter-owes-me").assertIsDisplayed()
        composeRule.onNodeWithTag("task-row-w-1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("task-row-w-all").assertDoesNotExist()

        // 全部 lets the rest through.
        composeRule.onNodeWithTag("task-filter-all").performClick()
        composeRule.onNodeWithTag("task-row-w-all").performScrollTo().assertIsDisplayed()

        // A row opens the task's detail, breakdown and history and all; 算完成 posts
        // `POST /api/v1/work/{id}/decisions` with `"decision":"done"`. The detail reads over the
        // network first, so the deep sections are waited for before they are scrolled to.
        composeRule.onNodeWithTag("task-row-w-1").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("task-detail").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("task-detail").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("task-history").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("task-decide-done").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("task-breakdown").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("task-child-w-2", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("task-history").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("task-decide-keep-open").assertDoesNotExist()
        composeRule.onNodeWithTag("task-decide-stop-ask").assertDoesNotExist()
        composeRule.onNodeWithTag("task-decide-done").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            posts.any { it.first == "/api/v1/work/w-1/decisions" && it.second.contains("\"decision\":\"done\"") }
        }
    }

    @Test
    fun aServerRefusalOfADecisionIsShownExactlyAsItCame() {
        val now = OffsetDateTime.now()
        val w1 = Work(
            id = "w-1",
            title = "Already decided elsewhere",
            state = "done",
            topLevelId = "w-1",
            waitsOnMe = true,
            deliverableIds = emptyList(),
            createdAt = now.minusDays(3),
            updatedAt = now,
            agentId = "agent-1",
            agentName = "Nova",
            waitKind = "review",
        )
        val refusalBody =
            "{\"code\":\"decision-refused\",\"error\":\"Another person already decided this task.\"}"
        seededPane(
            inbox = listOf(
                InboxItem(
                    id = "review:w-1", kind = "review", title = w1.title, detail = "",
                    decision = true, actions = listOf("done"), stepUpRequired = false, workId = w1.id,
                ),
            ),
            work = listOf(w1),
            workById = { id -> if (id == "w-1") w1 else null },
            history = emptyList(),
            postAnswer = { request ->
                posts.add(request.path to request.body?.toString(StandardCharsets.UTF_8).orEmpty())
                TransportResponse(409, emptyMap(), refusalBody.toByteArray(StandardCharsets.UTF_8))
            },
        )
        openMattersSegment()

        composeRule.onNodeWithTag("matters-segment-tasks").performClick()
        composeRule.onNodeWithTag("task-row-w-1").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("task-detail").fetchSemanticsNodes().isNotEmpty()
        }
        // The buttons stand once the work is read; the refusal is waited for, then read where it
        // stands beside them.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("task-decide-done").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("task-decide-keep-open").assertDoesNotExist()
        composeRule.onNodeWithTag("task-decide-stop-ask").assertDoesNotExist()
        composeRule.onNodeWithTag("task-decide-done").performScrollTo().performClick()

        // The server's own sentence, word for word, beside the buttons (and nothing else moved).
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("task-refused-reason", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("task-refused-reason", useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Another person already decided this task.", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun savedOfflineRefusalIsPendingUntilItReachesTheServer() {
        val online = AtomicBoolean(false)
        val received = CopyOnWriteArrayList<TransportRequest>()
        val reconnect = mutableStateOf<ReconnectedInbox?>(null)
        val coordinator = showEnterpriseApproval(reconnect, stillPending = { received.isEmpty() }) { request ->
            if (!online.get()) throw ConnectException("Fixture is offline")
            received += request
            TransportResponse(200)
        }
        val activity = composeRule.activity
        val queued = composeRule.onNodeWithText(activity.getString(R.string.inbox_decision_queued))
        val failed = composeRule.onNodeWithText(activity.getString(R.string.inbox_action_failed))
        val approved = composeRule.onNodeWithText(activity.getString(R.string.inbox_approval_confirmed))

        composeRule.onNodeWithText(activity.getString(R.string.inbox_refuse)).performClick()
        queued.assertIsDisplayed()
        failed.assertDoesNotExist()
        approved.assertDoesNotExist()
        assertEquals(0, received.size)

        online.set(true)
        val refreshed = checkNotNull(runBlocking { coordinator.replayDecisionsAfterReconnect() })
        composeRule.runOnIdle { reconnect.value = refreshed }
        composeRule.onNodeWithText(activity.getString(R.string.inbox_empty)).assertIsDisplayed()
        queued.assertDoesNotExist()
        failed.assertDoesNotExist()
        approved.assertDoesNotExist()
        val sent = LumenBoxJson.default.decodeFromString(
            ApprovalDecision.serializer(), checkNotNull(received.single().body).toString(StandardCharsets.UTF_8),
        )
        assertEquals(ApprovalDecision(decision = "deny"), sent)
    }

    @Test
    fun declinedReplayReplacesPendingWithFailure() {
        val status = AtomicInteger(0)
        val delivered = AtomicBoolean(false)
        val reconnect = mutableStateOf<ReconnectedInbox?>(null)
        val coordinator = showEnterpriseApproval(reconnect, stillPending = { !delivered.get() }) {
            val code = status.get()
            if (code == 0) throw ConnectException("Fixture is offline")
            if (code == 200) delivered.set(true)
            TransportResponse(code)
        }
        val activity = composeRule.activity
        val queued = composeRule.onNodeWithText(activity.getString(R.string.inbox_decision_queued))
        composeRule.onNodeWithText(activity.getString(R.string.inbox_refuse)).performClick()
        queued.assertIsDisplayed()

        status.set(403)
        val rejected = checkNotNull(runBlocking { coordinator.replayDecisionsAfterReconnect() })
        composeRule.runOnIdle { reconnect.value = rejected }
        val failure = composeRule.onNodeWithText(activity.getString(R.string.inbox_action_failed))
        failure.assertIsDisplayed()
        queued.assertDoesNotExist()
        composeRule.onNodeWithText(activity.getString(R.string.inbox_approval_confirmed)).assertDoesNotExist()

        status.set(200)
        val refreshed = checkNotNull(runBlocking { coordinator.replayDecisionsAfterReconnect() })
        composeRule.runOnIdle { reconnect.value = refreshed }
        composeRule.onNodeWithText(activity.getString(R.string.inbox_empty)).assertIsDisplayed()
        failure.assertDoesNotExist()
    }

    @Test
    fun aQueuedApprovalCannotBeSubmittedAgainAsARefusal() {
        val online = AtomicBoolean(false)
        val received = CopyOnWriteArrayList<String>()
        val reconnect = mutableStateOf<ReconnectedInbox?>(null)
        val coordinator = showEnterpriseApproval(reconnect, stillPending = { received.isEmpty() }) { request ->
            if (!online.get()) throw ConnectException("Fixture is offline")
            val decision = LumenBoxJson.default.decodeFromString(
                ApprovalDecision.serializer(), checkNotNull(request.body).toString(StandardCharsets.UTF_8),
            )
            received += decision.decision
            TransportResponse(if (decision.decision == "allow") 200 else 409)
        }
        val activity = composeRule.activity
        val queued = composeRule.onNodeWithText(activity.getString(R.string.inbox_decision_queued))
        composeRule.onNodeWithText(activity.getString(R.string.inbox_allow_once)).performClick()
        queued.assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.inbox_refuse)).assertIsNotEnabled()
        queued.assertIsDisplayed()

        online.set(true)
        val refreshed = checkNotNull(runBlocking { coordinator.replayDecisionsAfterReconnect() })
        composeRule.runOnIdle { reconnect.value = refreshed }
        composeRule.onNodeWithText(activity.getString(R.string.inbox_action_failed)).assertDoesNotExist()
        queued.assertDoesNotExist()
        assertEquals(listOf("allow"), received.toList())
    }

    @Test
    fun permissionErrorIsNotPresentedAsWaitingToSend() {
        val reason = "This member cannot answer this approval."
        showEnterpriseApproval(mutableStateOf(null), stillPending = { true }) {
            TransportResponse(403, emptyMap(), """{"code":"forbidden","error":"$reason"}""".toByteArray())
        }
        val activity = composeRule.activity
        composeRule.onNodeWithText(activity.getString(R.string.inbox_refuse)).performClick()
        composeRule.onNodeWithText(activity.getString(R.string.inbox_submit_failed, "forbidden", reason))
            .assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.inbox_decision_queued)).assertDoesNotExist()
    }

    private fun showEnterpriseApproval(
        reconnect: MutableState<ReconnectedInbox?>,
        stillPending: () -> Boolean,
        post: (TransportRequest) -> TransportResponse,
    ): NeedsYouInboxCoordinator {
        val store = InstallationStore(InMemoryKeyStoreVault(), Files.createTempDirectory("lumenbox-inbox-feedback").toFile())
        val connection = InstallationConnection(
            id = "inbox-feedback",
            connId = "c_feedback",
            kind = InstallationConnection.Kind.ORGANISATION,
            displayName = "Test organisation",
            serverOriginOrRelayUrl = "https://inbox.example",
        )
        store.addConnection(connection)
        val approval = InboxItem(
            id = "approval:fixture",
            kind = "approval",
            title = "Review fixture",
            detail = "",
            decision = true,
            actions = listOf("allow", "deny"),
            stepUpRequired = false,
            approval = InboxApproval(id = "fixture", description = "Review a sample", scopes = listOf("once"), requestedAt = OffsetDateTime.now()),
        )
        val transport = ApiTransport { request ->
            if (request.method == "POST") {
                post(request)
            } else {
                val page = InboxPage(items = if (stillPending()) listOf(approval) else emptyList())
                TransportResponse(200, emptyMap(), LumenBoxJson.default.encodeToString(InboxPage.serializer(), page).toByteArray())
            }
        }
        val coordinator = NeedsYouInboxCoordinator(
            connection.id, store, { transport }, organisationSessionId = connection.connId,
        )
        val items = mutableStateOf(runBlocking { coordinator.refreshInbox() })
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                MaterialTheme {
                    NeedsYouInboxSection(
                        items = reconnect.value?.items ?: items.value,
                        isOnline = true,
                        coordinator = coordinator,
                        onItemsChanged = { items.value = it },
                        reconnectInboxRead = reconnect.value,
                    )
                }
            }
        }
        return coordinator
    }

    @Test
    fun anAnswerTheInstallationRefusesKeepsItsWordsInTheField() {
        // Answered in the row and refused: the words stay in the field, to be changed and sent again.
        val question = InboxItem(
            id = "question:q_1",
            kind = "question",
            title = "Which region?",
            detail = "One word is enough.",
            decision = true,
            actions = listOf("answer"),
            stepUpRequired = false,
            deadline = OffsetDateTime.now().plusHours(2),
        )
        seededPane(
            inbox = listOf(question),
            work = emptyList(),
            postAnswer = { request ->
                posts.add(request.path to request.body?.toString(StandardCharsets.UTF_8).orEmpty())
                TransportResponse(
                    409,
                    emptyMap(),
                    "{\"code\":\"answer-refused\",\"error\":\"The question was closed.\"}".toByteArray(StandardCharsets.UTF_8),
                )
            },
        )
        openMattersSegment()

        composeRule.onNodeWithTag("inbox-row-answer-question:q_1", useUnmergedTree = true)
            .performScrollTo().performTextInput("keep me")
        for (filter in listOf(R.string.parity_approvals, R.string.parity_all)) {
            composeRule.onNodeWithText(composeRule.activity.getString(filter)).performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("inbox-row-answer-question:q_1", useUnmergedTree = true)
            .performScrollTo().assertTextContains("keep me")
        composeRule.onNodeWithTag("inbox-row-answer-submit-question:q_1", useUnmergedTree = true)
            .performScrollTo().fetchSemanticsNode().config[SemanticsActions.OnClick]?.action?.invoke()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            posts.any { it.first.startsWith("/api/v1/inbox/") && it.first.endsWith("/answer") && it.second.contains("keep me") }
        }
        // The refusal came back — the row is no longer busy, its way out is enabled again — and the
        // words are still where they were typed.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onNodeWithTag("inbox-row-answer-submit-question:q_1", useUnmergedTree = true)
                .fetchSemanticsNode().config.contains(SemanticsProperties.Disabled).not()
        }
        composeRule.onNodeWithTag("inbox-row-answer-question:q_1", useUnmergedTree = true)
            .assertTextContains("keep me")
    }
}
