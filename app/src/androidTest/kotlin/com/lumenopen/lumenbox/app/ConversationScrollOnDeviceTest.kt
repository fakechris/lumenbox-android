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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.ConversationComposerAttachmentDrafts
import com.lumenopen.lumenbox.app.ui.ImmersiveStreamingConversationScreen
import com.lumenopen.lumenbox.app.ui.conversationComposerSaveableStateKey
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.LiveTurnDraft
import com.lumenopen.lumenbox.conversation.messageRoleFor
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
    private val messages = mutableStateOf(history)
    private val scrollToLatest = mutableStateOf(false)
    private val workBarShown = mutableStateOf(false)

    private val live = mutableStateOf<LiveTurnDraft?>(null)

    private fun showConversation() {
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                val holder = rememberSaveableStateHolder()
                if (opened.value) {
                    holder.SaveableStateProvider(conversationComposerSaveableStateKey("personal", conversationId)) {
                        Column(Modifier.safeDrawingPadding()) {
                            if (workBarShown.value) Spacer(Modifier.height(160.dp))
                            ImmersiveStreamingConversationScreen(
                                conversationId = conversationId,
                                composerAttachmentDrafts = drafts,
                                summary = null,
                                messages = messages.value,
                                pendingQuestions = emptyList(),
                                liveTurn = live.value,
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
                                onSendPrompt = { _, _ -> },
                                onOpenDeliverableId = {},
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
}
