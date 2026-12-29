package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.ConversationComposerAttachmentDrafts
import com.lumenopen.lumenbox.app.ui.ImmersiveStreamingConversationScreen
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.conversation.WorkItemSummary
import com.lumenopen.lumenbox.conversation.WorkStateKind
import com.lumenopen.lumenbox.conversation.messageRoleFor
import com.lumenopen.lumenbox.generated.models.WorkPageCounts
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatLayoutOnDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val files = TemporaryFolder()

    @Test
    fun toolsAndWorkStayAccessibleWithoutPermanentRows() {
        val conversationId = "personal-main"
        fun message(id: Int, kind: String, text: String) = CommittedMessage(
            id = id.toString(),
            conversationId = conversationId,
            role = messageRoleFor(kind),
            text = text,
            createdAt = "2026-12-26T04:${35 + id}:32Z",
            kind = kind,
        )
        val history = listOf(
            message(1, "person", "周末带爸妈去杭州，住在西湖边。\n帮我把行程排得轻松些。"),
            message(2, "agent", "周六上午去西湖，下午留给老街。\n周日只安排植物园，午饭后返程。\n每天只去一两个地方，\n累了就回酒店休息。"),
            message(3, "person", "如果周六下雨呢？"),
            message(4, "agent", "把西湖换成省博物馆，老街照旧。\n两处之间坐地铁，路上约半小时。\n要我把雨天方案也加进行程吗？"),
        )
        val work = List(2) {
            WorkItemSummary(
                "w$it", "Task $it", OpenEnum.Known(WorkStateKind.DOING, "doing"),
                agentId = "ada", updatedAt = history.last().createdAt, displayState = "stuck", activity = "blocked",
            )
        }
        var sent = ""
        var desktopOpened = false
        val drafts = ConversationComposerAttachmentDrafts("personal")
        val transport = ApiTransport { request ->
            val json = when (request.path) {
                "/api/v1/routines" -> """{"items":[{"id":"daily","name":"Digest","agentId":"ada","kind":"schedule",
                    "schedule":"0 8 * * *","described":"08:00","enabled":true,"mode":"auto","running":false,"failures":0}]}"""
                "/api/v1/routines/daily/runs" -> """{"routineId":"daily","failures":0,"doneMeans":"ended",
                    "items":[{"startedAt":"2026-12-26T08:00:00Z","outcome":"done","output":"Morning report"}]}"""
                else -> return@ApiTransport TransportResponse(404)
            }
            TransportResponse(200, body = json.toByteArray())
        }
        val inbox = NeedsYouInboxCoordinator(
            "personal", InstallationStore(InMemoryKeyStoreVault(), files.newFolder()), transportProvider = { transport },
        )
        compose.runOnUiThread {
            compose.activity.setContent {
                ImmersiveStreamingConversationScreen(
                    conversationId = conversationId,
                    composerAttachmentDrafts = drafts,
                    inboxCoordinator = inbox,
                    summary = ConversationSummary(conversationId, "Ada", "ada", "Ada"),
                    agentWork = work,
                    workCounts = WorkPageCounts(
                        blocked = 2, running = 0, queued = 0, waiting = 0, ended = 0, unknown = 0, waitsOnMe = 0,
                    ),
                    scrollToLatestOnOpen = true,
                    canWatchDesktop = true,
                    messages = history,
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
                    onSendPrompt = { text, _ -> sent = text },
                    onOpenDesktop = { desktopOpened = true },
                    onOpenDeliverableId = {},
                    onOpenQuestionInbox = {},
                )
            }
        }
        fun label(id: Int) = compose.activity.getString(id)
        fun icon(id: Int) = compose.onNodeWithContentDescription(label(id))
        compose.onNodeWithText("Task 0").assertDoesNotExist()
        val resources = compose.activity.resources
        compose.onNodeWithText(resources.getQuantityString(R.plurals.need_dock_pin_blocked, 2, 2)).assertIsDisplayed()
        compose.onNodeWithText(resources.getQuantityString(R.plurals.need_dock_pin_underway, 2, 2)).assertDoesNotExist()
        icon(R.string.need_dock_pin_expand).performClick()
        compose.onAllNodesWithText(label(R.string.work_display_stuck)).onLast().assertIsDisplayed()
        compose.onNodeWithText("Task 0").assertIsDisplayed().performClick()
        compose.onNodeWithText("Task 0").assertDoesNotExist()

        compose.onNodeWithText("Ada").performClick()
        compose.onNodeWithText("Ada").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.desktop_watch_live)).performClick()
        compose.runOnIdle { check(desktopOpened) }
        icon(R.string.conversation_actions).performClick()
        compose.onNodeWithText(label(R.string.conversation_routines)).performClick()
        compose.onNodeWithText("Digest").performClick()
        compose.onNodeWithText("Morning report").assertIsDisplayed()
        compose.onAllNodesWithText(label(R.string.shell_close)).onLast().performClick()
        compose.onNodeWithText(label(R.string.shell_close)).performClick()
        icon(R.string.conversation_actions).performClick()
        compose.onNodeWithText(label(R.string.parity_controls)).assertIsDisplayed().performClick()
        compose.onNodeWithText(label(R.string.shell_close)).assertIsDisplayed().performClick()

        val send = icon(R.string.conversation_send)
        send.assertIsNotEnabled()
        val mention = compose.onNodeWithText(label(R.string.conversation_mention_chip))
        mention.assertDoesNotExist()
        icon(R.string.conversation_tools).performClick()
        compose.onNodeWithText(label(R.string.conversation_skill_chip)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.conversation_image_chip)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.conversation_file_chip)).assertIsDisplayed()
        mention.performClick()
        mention.assertDoesNotExist()

        val composer = compose.onNode(hasSetTextAction())
        composer.assertTextContains("@")
        composer.performTextInput("Ada")
        send.performClick()
        compose.runOnIdle { check(sent == "@Ada") }
    }
}
