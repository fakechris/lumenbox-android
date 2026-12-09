package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.ConversationComposerAttachmentDrafts
import com.lumenopen.lumenbox.app.ui.ImmersiveStreamingConversationScreen
import com.lumenopen.lumenbox.app.ui.conversationComposerSaveableStateKey
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.messageRoleFor
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationScrollOnDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun directorySendOverridesSavedHistoryOnceWithoutInterruptingLaterBrowsing() {
        val conversationId = "main-chat"
        val drafts = ConversationComposerAttachmentDrafts("personal")
        fun message(index: Int, text: String) = CommittedMessage(
            id = "message-$index",
            conversationId = conversationId,
            role = messageRoleFor("person"),
            text = text,
            createdAt = "2026-12-08T12:00:00Z",
            kind = "person",
        )
        val history = (1..30).map { message(it, "History $it") }
        val opened = mutableStateOf(true)
        val messages = mutableStateOf(history)
        val scrollToLatest = mutableStateOf(false)
        val workBarShown = mutableStateOf(false)

        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                val holder = rememberSaveableStateHolder()
                if (opened.value) {
                    holder.SaveableStateProvider(conversationComposerSaveableStateKey("personal", conversationId)) {
                        Column {
                            if (workBarShown.value) Spacer(Modifier.height(160.dp))
                            ImmersiveStreamingConversationScreen(
                                conversationId = conversationId,
                                composerAttachmentDrafts = drafts,
                                summary = null,
                                messages = messages.value,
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
