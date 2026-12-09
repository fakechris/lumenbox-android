package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.ui.ConversationComposerAttachmentDrafts
import com.lumenopen.lumenbox.app.ui.ImmersiveStreamingConversationScreen
import com.lumenopen.lumenbox.app.ui.NewConversationRosterSheet
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainConversationAudienceOnDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val isChinese: Boolean
        get() = (InstrumentationRegistry.getArguments().getString("expectedLanguage")
            ?: compose.activity.resources.configuration.locales[0].language) == "zh"

    private fun notice() = compose.onNodeWithText(
        if (isChinese) "组织内其他有权访问此智能体的人可能看到你的消息。"
        else "Other members with access to this agent may see your messages.",
    )

    @Test
    fun sendSheetExplainsDestinationAndAudienceOnlyForOrganisationMainChat() {
        val organisation = mutableStateOf(true)
        val main = mutableStateOf(true)
        compose.runOnUiThread {
            compose.activity.setContent {
                NewConversationRosterSheet(
                    agents = listOf(AgentDesktopSummary(id = "agent", name = "Fixture")),
                    templates = emptyList(),
                    isHostReachable = true,
                    isSubmitting = false,
                    errorMessage = null,
                    startsInMainConversation = main.value,
                    isOrganisation = organisation.value,
                    onDismiss = {},
                    onCreateRequested = { _, _, _, _, _, _ -> },
                )
            }
        }
        val destination = compose.onNodeWithText(
            if (isChinese) "选择一位智能体，消息将发到它的主对话。"
            else "Choose an agent to send a message to its main conversation.",
        )
        destination.assertIsDisplayed()
        notice().assertIsDisplayed()
        compose.runOnIdle { organisation.value = false }
        destination.assertIsDisplayed()
        notice().assertDoesNotExist()
        compose.runOnIdle {
            organisation.value = true
            main.value = false
        }
        notice().assertDoesNotExist()
    }

    @Test
    fun composerShowsAudienceOnlyWhenOrganisationMainChatIsKnown() {
        val organisation = mutableStateOf(true)
        val kind = mutableStateOf<String?>("main")
        val drafts = ConversationComposerAttachmentDrafts("fixture")
        compose.runOnUiThread {
            compose.activity.setContent {
                ImmersiveStreamingConversationScreen(
                    conversationId = "conversation",
                    composerAttachmentDrafts = drafts,
                    summary = ConversationSummary("conversation", "Fixture", "agent", kind = kind.value),
                    isOrganisation = organisation.value,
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
                    onSendPrompt = { _, _ -> },
                    onOpenDeliverableId = {},
                    onOpenQuestionInbox = {},
                )
            }
        }
        notice().assertIsDisplayed()
        compose.runOnIdle { kind.value = "other" }
        notice().assertDoesNotExist()
        compose.runOnIdle { kind.value = null }
        notice().assertDoesNotExist()
        compose.runOnIdle {
            kind.value = "main"
            organisation.value = false
        }
        notice().assertDoesNotExist()
    }
}
