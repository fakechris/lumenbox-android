package com.lumenopen.lumenbox.app

import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.ConversationComposerAttachmentDrafts
import com.lumenopen.lumenbox.app.ui.ImmersiveStreamingConversationScreen
import com.lumenopen.lumenbox.app.ui.MeTheme
import com.lumenopen.lumenbox.app.ui.conversationComposerSaveableStateKey
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.DeliverablePreviewTicket
import com.lumenopen.lumenbox.conversation.LiveTurnDraft
import com.lumenopen.lumenbox.conversation.ShowUiCard
import com.lumenopen.lumenbox.conversation.ShowUiCardAction
import com.lumenopen.lumenbox.conversation.ShowUiEvent
import com.lumenopen.lumenbox.conversation.ToolRunStatus
import com.lumenopen.lumenbox.conversation.ToolTimelineEntry
import com.lumenopen.lumenbox.conversation.messageRoleFor
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.conversation.toDomain
import com.lumenopen.lumenbox.generated.models.Message
import com.lumenopen.lumenbox.generated.models.MessageCard
import com.lumenopen.lumenbox.generated.models.SidechatLink
import com.lumenopen.lumenbox.conversation.ConversationNotFoundException
import kotlinx.serialization.json.*
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationScrollOnDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val conversationId = "main-chat"
    private val drafts = ConversationComposerAttachmentDrafts("personal")
    private fun message(index: Int, text: String) = CommittedMessage(
        id = "message-$index",
        conversationId = conversationId,
        role = messageRoleFor("person"),
        text = text,
        createdAt = "2026-12-08T12:00:00Z",
        kind = "person",
    )
    private val history = (1..30).map { message(it, "History $it") }
    private val opened = mutableStateOf(true)
    private val side = mutableStateOf<String?>(null)
    private val messages = mutableStateOf(history)
    private val scrollToLatest = mutableStateOf(false)
    private val workBarShown = mutableStateOf(false)

    private val live = mutableStateOf<LiveTurnDraft?>(null)

    private fun showConversation(
        startSidechat: (suspend (String, String, String) -> String)? = null,
        openSidechat: (String) -> Unit = {},
        onCardAction: (String, ShowUiEvent) -> Unit = { _, _ -> },
        preview: suspend (String, Boolean) -> DeliverablePreviewTicket? = { _, _ -> null },
    ) {
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                MeTheme(appearance = null) {
                    val holder = rememberSaveableStateHolder()
                    if (opened.value) {
                        val active = side.value ?: conversationId
                        holder.SaveableStateProvider(conversationComposerSaveableStateKey("personal", active)) {
                            Column(Modifier.safeDrawingPadding()) {
                                if (workBarShown.value) Spacer(Modifier.height(160.dp))
                                ImmersiveStreamingConversationScreen(
                                    conversationId = active,
                                    isSidechat = side.value != null,
                                    composerAttachmentDrafts = drafts,
                                    summary = null,
                                    messages = if (side.value == null) messages.value else
                                        listOf(message(100, "Side answer").copy(conversationId = active)),
                                    pendingQuestions = emptyList(),
                                    liveTurn = live.value?.takeIf { it.conversationId == active },
                                    agents = emptyList(),
                                    templates = emptyList(),
                                    skills = emptyList(),
                                    skillStatus = null,
                                    isHostReachable = true,
                                    feedback = null,
                                    load = ConversationLoad.Loaded,
                                    onRetry = {},
                                    onUndeliveredAction = { _, _ -> },
                                    onBackToList = { side.value = null },
                                    onStartSidechat = startSidechat,
                                    onOpenSidechat = openSidechat,
                                    onStopTurn = {},
                                    onCardAction = onCardAction,
                                    onSendPrompt = { _, _ -> },
                                    onOpenDeliverableId = {},
                                    resolveDeliverablePreview = preview,
                                    onOpenQuestionInbox = {},
                                    modifier = Modifier.weight(1f),
                                    scrollToLatestOnOpen = scrollToLatest.value,
                                    onConsumedScrollToLatest = { scrollToLatest.value = false },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun longPressRetriesTheSameSidechatAndRestoresMainDraftAndPosition() {
        val point = "a".repeat(32)
        val source = history[11].copy(sidePoint = point)
        messages.value = history.toMutableList().apply { set(11, source) }
        val requests = mutableListOf<Triple<String, String, String>>()
        val visits = mutableListOf<String>()
        showConversation(
            startSidechat = { cutoff, question, key ->
                requests += Triple(cutoff, question, key)
                if (requests.size == 1) throw java.io.IOException()
                "side"
            },
            openSidechat = {
                visits += it
                side.value = it
            },
        )
        composeRule.onNode(hasSetTextAction()).performTextInput("Main draft")
        composeRule.onNodeWithTag("conversation-timeline").performScrollToIndex(11)
        fun longPress() = composeRule.onNodeWithText("History 12").performTouchInput { longClick() }
        fun send() = composeRule.onNode(hasText(composeRule.activity.getString(R.string.conversation_send))
            and hasAnyAncestor(isDialog())).performClick()
        longPress()
        composeRule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("Why?")
        send()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.sidechat_failed)).assertExists()
        send()
        composeRule.onNodeWithText("Side answer").assertIsDisplayed()
        composeRule.onNodeWithText("Main draft").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(listOf("side"), visits)
            assertEquals(2, requests.size)
            assertEquals(Triple(point, "Why?", requests.first().third), requests.last())
            messages.value = history.toMutableList().apply {
                set(12, history[12].copy(sidePoint = "b".repeat(32)))
                set(11, source.copy(sidechats = listOf(SidechatLink("side", "Existing thread"))))
            }
            live.value = LiveTurnDraft("side", "live", responseText = "Side reply in progress")
        }
        val stop = composeRule.activity.getString(R.string.conversation_stop)
        composeRule.onNodeWithText(stop).assertExists()
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.sidechat_back)).performClick()
        composeRule.onNodeWithText(stop).assertDoesNotExist()
        composeRule.onNodeWithText("Side reply in progress").assertDoesNotExist()
        composeRule.onNodeWithText("Main draft").assertExists()
        composeRule.onNodeWithText("History 12").assertIsDisplayed()
        longPress()
        composeRule.onNodeWithText("Existing thread").performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(listOf("side", "side"), visits)
            assertEquals(2, requests.size)
        }
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.sidechat_back)).performClick()
        composeRule.onNodeWithText("History 13").performTouchInput { longClick() }
        composeRule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("Another question")
        send()
        composeRule.runOnIdle {
            assertEquals("b".repeat(32), requests.last().first)
            assertNotEquals(requests.first().third, requests.last().third)
        }
    }

    @Test
    fun expiredSidechatPointKeepsQuestionUntilAnotherSourceIsSelected() {
        val points = listOf("a".repeat(32), "b".repeat(32))
        messages.value = points.mapIndexed { index, point -> history[index].copy(sidePoint = point) }
        val requests = mutableListOf<Triple<String, String, String>>()
        showConversation(startSidechat = { cutoff, question, key ->
            requests += Triple(cutoff, question, key)
            if (cutoff == points.first()) throw ConversationNotFoundException()
            "side"
        })
        fun press(index: Int) = composeRule.onNodeWithText("History $index").performTouchInput { longClick() }
        fun send() = composeRule.onNode(hasText(composeRule.activity.getString(R.string.conversation_send))
            and hasAnyAncestor(isDialog())).performClick()
        press(1)
        composeRule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("Why?")
        send()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.sidechat_refresh)).performClick()
        press(2)
        composeRule.onNodeWithText("Why?").assertExists()
        send()
        composeRule.runOnIdle {
            assertEquals(points, requests.map { it.first })
            assertEquals(listOf("Why?", "Why?"), requests.map { it.second })
            assertEquals(2, requests.map { it.third }.distinct().size)
        }
    }

    @Test
    fun hostCardsRenderAndSendTypedSelections() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val examples = assets.open("showui.json").bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonArray }
        messages.value = examples.mapIndexed { index, example ->
            val card = example.jsonObject
            val wire = card.getValue("messages").jsonArray
            val id = wire.first().jsonObject.getValue("createSurface").jsonObject.getValue("surfaceId").jsonPrimitive.content
            Message(
                "card-$index", conversationId, "card",
                card = MessageCard(id, wire.toString(), card.getValue("title").jsonPrimitive.content),
            ).toDomain()
        }
        val sent = mutableListOf<JsonObject>()
        showConversation(onCardAction = { id, event ->
            sent += buildJsonObject {
                put("surfaceId", id)
                put("name", event.name)
                put("context", event.context!!)
            }
        })
        fun at(index: Int) = composeRule.onNodeWithTag("conversation-timeline").performScrollToIndex(index)
        at(0)
        composeRule.onNodeWithText("Tue 8s").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Verifying builds").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("updateComponents", substring = true).assertDoesNotExist()
        at(1)
        composeRule.onNodeWithText("Tests").performScrollTo().performClick()
        composeRule.onNodeWithText("Beta").performScrollTo().performClick()
        composeRule.onNodeWithText("Owner").performScrollTo().performTextInput("Mina")
        composeRule.onNodeWithText("Notify team").performScrollTo().performSemanticsAction(SemanticsActions.OnClick).assertIsOn()
        composeRule.onNodeWithText("Send review").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        at(2)
        composeRule.onNodeWithText("Hold").assertExists()
        composeRule.onNodeWithText("Publish").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals(examples.mapNotNull { it.jsonObject["expected"] }, sent) }
    }

    @Test
    fun wholeTurnKeepsActionsErrorsAndReadingPosition() {
        fun process(index: Int, thought: String) = message(index, "").copy(
            role = messageRoleFor("agent"), kind = "agent", thinking = thought,
        )
        val first = listOf(
            message(1, "Review the report"),
            process(2, "Reading the report"),
            process(3, "Checking the figures").copy(
                text = "The report is ready.",
                toolCalls = listOf(
                    ToolTimelineEntry("a", "Publish request", ToolRunStatus.fromWire("awaiting_approval")),
                    ToolTimelineEntry("b", "Export", ToolRunStatus.fromWire("failed"), "Disk full"),
                ),
                cards = listOf(ShowUiCard("review", "Publish report?", actions = listOf(ShowUiCardAction("yes", "Approve report")))),
                deliverableIds = listOf("report.md"),
            ),
        )
        val second = listOf(message(4, "Check the appendix"), process(5, "Reading appendix"), process(6, "Checking dates"))
        messages.value = first + second + history.drop(6)
        showConversation(
            onCardAction = { card, action ->
                check(card == "review" && action.name == "yes")
                messages.value = messages.value.map {
                    if (it.id != "message-3") it else it.copy(
                        cards = emptyList(),
                        text = "Publication approved.",
                        toolCalls = it.toolCalls.filterNot { tool -> tool.id == "a" },
                    )
                }
            },
            preview = { id, _ ->
                check(id == "report.md")
                DeliverablePreviewTicket(
                    id, "Quarterly report", "text/markdown", url = "https://example.invalid/report",
                    expiresAt = "2030-01-01T00:00:00Z", inlinePreviewText = "Revenue increased by 12%.",
                )
            },
        )
        fun at(index: Int) = composeRule.onNodeWithTag("conversation-timeline").performScrollToIndex(index)
        fun control(index: Int) = composeRule.onNodeWithTag("turn-process:message-$index")
        at(4)
        control(5).performClick()
        composeRule.onNodeWithText("Reading appendix").assertIsDisplayed()
        at(0)
        control(2).performClick()
        at(2)
        composeRule.onNodeWithText("Checking the figures").assertDoesNotExist()
        composeRule.onNodeWithText("Disk full", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Publish request", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("The report is ready.").assertIsDisplayed()
        composeRule.onNodeWithText("Approve report").performScrollTo().performClick()
        composeRule.onNodeWithText("Publication approved.").assertIsDisplayed()
        composeRule.onNodeWithText("Approve report").assertDoesNotExist()
        composeRule.onNodeWithText("report.md").performScrollTo().performClick()
        composeRule.onNodeWithText("Revenue increased by 12%.").assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.board_close)).performClick()
        composeRule.runOnIdle {
            messages.value = messages.value.toMutableList().apply { add(3, process(40, "Checking citations")) }
        }
        at(4)
        composeRule.onNodeWithText("Reading appendix").assertIsDisplayed()
        at(3)
        composeRule.onNodeWithText("Check the appendix").assertIsDisplayed()
        composeRule.onNodeWithText("Checking citations").assertDoesNotExist()
        at(1)
        val before = control(2).getUnclippedBoundsInRoot().top
        control(2).performClick()
        composeRule.onNodeWithText("Reading the report").assertIsDisplayed()
        check(control(2).getUnclippedBoundsInRoot().top == before)
        composeRule.onNodeWithText("Reading the report").performClick()
        composeRule.onNodeWithText("Reading the report").assertDoesNotExist()
        at(3)
        composeRule.onNodeWithText("Checking citations").assertIsDisplayed()
    }

    @Test
    fun questionDirectoryTracksLoadedMessagesAndPausesFollowUntilJumpToLatest() {
        val question = "When is the release?"
        fun turn(index: Int) = listOf(
            message(index, if (index <= 2) question else "Follow-up $index"),
            message(100 + index, "Answer $index").copy(role = messageRoleFor("agent"), kind = "agent"),
        )
        val turns = (1..12).flatMap(::turn)
        fun openDirectory() = composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.conversation_questions),
        ).performClick()
        fun dialogText(id: Int) = composeRule.onNode(
            hasText(composeRule.activity.getString(id)) and hasAnyAncestor(isDialog()),
        )
        fun previewSecond() {
            composeRule.onAllNodes(hasText(question) and hasAnyAncestor(isDialog()))[1].performClick()
        }

        messages.value = listOf(turns.last())
        showConversation()
        openDirectory()
        dialogText(R.string.conversation_question_empty).assertIsDisplayed()
        composeRule.runOnIdle { messages.value = turns.take(2) }
        composeRule.onNode(hasText(question) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        composeRule.runOnIdle {
            messages.value = turns
            scrollToLatest.value = true
        }
        dialogText(R.string.conversation_question_cancel).performClick()
        composeRule.onNodeWithText("Answer 12").assertIsDisplayed()
        val before = composeRule.onNodeWithText("Answer 12").getUnclippedBoundsInRoot()
        openDirectory()
        previewSecond()
        dialogText(R.string.conversation_question_cancel).performClick()
        check(composeRule.onNodeWithText("Answer 12").getUnclippedBoundsInRoot() == before)

        openDirectory()
        previewSecond()
        composeRule.runOnIdle { messages.value = turn(0) + turns }
        dialogText(R.string.conversation_question_jump).performClick()
        fun assertSecond() {
            composeRule.onNodeWithText("Answer 2").assertIsDisplayed()
            composeRule.onNodeWithText("Answer 1").assertIsNotDisplayed()
        }
        assertSecond()
        composeRule.runOnIdle {
            messages.value = turn(-1) + messages.value
            live.value = LiveTurnDraft(conversationId, "live", responseText = "Streaming")
        }
        assertSecond()
        composeRule.onNode(hasSetTextAction()).performClick().performTextInput("draft")
        composeRule.runOnIdle { live.value = live.value!!.copy(responseText = "Streaming reply") }
        assertSecond()
        composeRule.runOnUiThread {
            val activity = composeRule.activity
            activity.getSystemService(InputMethodManager::class.java)
                .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
        }
        assertSecond()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.conversation_jump_to_bottom)).performClick()
        composeRule.onNodeWithText("Streaming reply").assertIsDisplayed()
        composeRule.runOnIdle {
            live.value = null
            messages.value += (13..25).flatMap(::turn)
        }
        composeRule.onNodeWithText("Answer 25").assertIsDisplayed()
    }

    @Test
    fun directorySendOverridesSavedHistoryOnceWithoutInterruptingLaterBrowsing() {
        showConversation()
        composeRule.onNodeWithText("History 1").assertIsDisplayed()
        composeRule.onNodeWithText("History 30").assertIsNotDisplayed()
        composeRule.runOnIdle { opened.value = false }
        composeRule.runOnIdle {
            messages.value = history + message(31, "Sent from directory")
            scrollToLatest.value = true
            opened.value = true
        }
        composeRule.onNodeWithText("Sent from directory").assertIsDisplayed()
        composeRule.runOnIdle { workBarShown.value = true }
        composeRule.onNodeWithText("Sent from directory").assertIsDisplayed()

        composeRule.onNodeWithTag("conversation-timeline").performTouchInput { swipeDown() }
        composeRule.onNodeWithText("Sent from directory").assertIsNotDisplayed()
        composeRule.runOnIdle {
            messages.value += message(32, "Incoming while reading history")
        }
        composeRule.onNodeWithText("Incoming while reading history").assertIsNotDisplayed()

        composeRule.runOnIdle { opened.value = false }
        composeRule.runOnIdle { opened.value = true }
        composeRule.onNodeWithText("Incoming while reading history").assertIsNotDisplayed()

        composeRule.runOnIdle { opened.value = false }
        composeRule.runOnIdle {
            val longMessage = (List(40) { "Long message paragraph ${it + 1}" } + "End of sent message")
                .joinToString("\n\n")
            messages.value += message(33, longMessage)
            workBarShown.value = false
            scrollToLatest.value = true
            opened.value = true
        }
        fun assertLongMessageEndIsInTimeline() {
            val viewport = composeRule.onNodeWithTag("conversation-timeline").getUnclippedBoundsInRoot()
            val end = composeRule.onNodeWithText("End of sent message", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            check(end.top >= viewport.top && end.bottom <= viewport.bottom) { "End $end outside $viewport" }
        }
        assertLongMessageEndIsInTimeline()
        composeRule.runOnIdle { workBarShown.value = true }
        assertLongMessageEndIsInTimeline()
    }

    @Test
    fun longStreamFollowsTheBottomEdge() = replayStream(readHistory = false)

    @Test
    fun readingInsideLastBubbleSurvivesDeltasToolsAndCommit() = replayStream(readHistory = true)

    @Test
    fun readingInsideDraftSurvivesCommitAlone() = replayStream(readHistory = true, deltas = 0)

    @Test
    fun readingInsidePersistedPrefixStaysPut() = replayStream(true, split = true)

    @Test
    fun followingTrimmedSuffixDoesNotLeaveBlankSpace() = replayStream(false, split = true)

    @Test
    fun savingPrefixDuringDragKeepsReadingPositionAfterRelease() =
        replayStream(true, split = true, hold = true)

    private fun replayStream(readHistory: Boolean, deltas: Int = 4, split: Boolean = false, hold: Boolean = false) {
        val tools = List(3) { ToolTimelineEntry("$it", "lookup", ToolRunStatus.fromWire("running")) }
        val prefix = "Start\n\n" + (1..20).joinToString("\n\n") {
            "## Section $it\n" + "Long answer ".repeat(24) +
                "[reference](https://example.org/" + "path/".repeat(18) + ")"
        } + "\n\n| Task | State |\n| --- | --- |\n| A | Running |\n\n"
        val draft = LiveTurnDraft(conversationId, "turn", responseText = prefix + "Tail")
        messages.value = emptyList()
        live.value = draft
        scrollToLatest.value = readHistory
        showConversation()
        val timeline = composeRule.onNodeWithTag("conversation-timeline")
        val viewport = timeline.getUnclippedBoundsInRoot()
        fun position() = composeRule.onNodeWithText("Start", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        fun assertVisible(label: String) {
            val bounds = composeRule.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
            check(bounds.top >= viewport.top && bounds.bottom <= viewport.bottom) { "$label $bounds outside $viewport" }
        }
        assertVisible("Tail")
        if (hold) {
            timeline.performTouchInput {
                down(center)
                moveTo(center.copy(y = height * 0.9f), 200)
            }
        } else if (readHistory) timeline.performTouchInput { swipeDown() }
        val anchor = position()
        if (readHistory) check(anchor < viewport.top)
        var body = draft.responseText
        if (deltas > 0) {
            composeRule.runOnIdle { live.value = draft.copy(toolCalls = tools) }
            if (readHistory) assertEquals(anchor, position()) else assertVisible("Tail")
        }
        repeat(deltas) {
            body += "\n\nMore $it"
            composeRule.runOnIdle { live.value = draft.copy(responseText = body, toolCalls = tools) }
            if (readHistory) check(position() == anchor) { "Reading moved from $anchor to ${position()}" }
            else assertVisible("More $it")
        }
        composeRule.runOnIdle {
            messages.value = listOf(CommittedMessage(
                id = "saved", conversationId = conversationId, role = messageRoleFor("agent"),
                text = if (split) prefix else body, createdAt = "2026-12-08T12:00:00Z", toolCalls = tools,
            ))
            live.value = if (split) draft.copy(responseText = body.removePrefix(prefix)) else null
        }
        if (readHistory) {
            check(position() == anchor) { "Commit moved from $anchor to ${position()}" }
            if (hold) {
                timeline.performTouchInput {
                    advanceEventTime(300)
                    up()
                }
                assertEquals(anchor, position())
            }
            val jump = composeRule.activity.getString(R.string.conversation_jump_to_bottom)
            composeRule.onNodeWithText(jump, substring = true).performClick()
        }
        assertVisible(if (deltas == 0) "Tail" else "More ${deltas - 1}")
    }

    @Test
    fun closingLinksAndRecognizingTablesNeverScrollBackwards() {
        val prefix = "Start\n\n" + "Long answer ".repeat(100) + "\n\n"
        val draft = LiveTurnDraft(conversationId, "turn", responseText = prefix)
        messages.value = emptyList()
        live.value = draft
        scrollToLatest.value = true
        showConversation()
        fun position() = composeRule.onNodeWithText("Start", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        var last = position()
        var body = prefix
        for (delta in listOf(
            "See [reference](https://example.org/", "path/".repeat(60), ")",
            "\n\n| " + "Header ".repeat(16) + "| State |\n| ---", " | --- |", "\n| A | Running |",
        )) {
            body += delta
            composeRule.runOnIdle { live.value = draft.copy(responseText = body) }
            val top = position()
            check(top <= last) { "Scrolled back from $last to $top" }
            last = top
        }
    }
}
