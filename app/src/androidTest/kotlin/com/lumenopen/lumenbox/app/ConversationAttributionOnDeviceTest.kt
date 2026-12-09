package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.ui.ConversationComposerAttachmentDrafts
import com.lumenopen.lumenbox.app.ui.ImmersiveStreamingConversationScreen
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.messageRoleFor
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationAttributionOnDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun sharedHistoryDoesNotClaimEitherPersonMessageAsMine() {
        val conversationId = "shared-main"
        fun message(id: String, kind: String, text: String, from: String? = null) = CommittedMessage(
            id = id,
            conversationId = conversationId,
            role = messageRoleFor(kind),
            text = text,
            createdAt = "2026-12-08T12:00:00Z",
            kind = kind,
            from = from,
        )
        val history = listOf(
            message("m1", "person", "First marker"),
            message("m2", "person", "Second marker", from = "feishu"),
            message("m3", "agent", "Agent reply"),
        )
        val drafts = ConversationComposerAttachmentDrafts("isolated-org")
        compose.runOnUiThread {
            compose.activity.setContent {
                ImmersiveStreamingConversationScreen(
                    conversationId = conversationId,
                    composerAttachmentDrafts = drafts,
                    summary = null,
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
                    onSendPrompt = { _, _ -> },
                    onOpenDeliverableId = {},
                    onOpenQuestionInbox = {},
                )
            }
        }
        val language = InstrumentationRegistry.getArguments().getString("expectedLanguage")
            ?: compose.activity.resources.configuration.locales[0].language
        val chinese = language == "zh"
        compose.onNodeWithText("First marker").assertIsDisplayed()
        compose.onNodeWithText("Second marker").assertIsDisplayed()
        compose.onAllNodesWithText(if (chinese) "用户" else "User").assertCountEquals(2)
        compose.onNodeWithText(if (chinese) "我" else "Me").assertDoesNotExist()
        compose.onNodeWithText(if (chinese) "智能体" else "Agent").assertIsDisplayed()
    }
}
