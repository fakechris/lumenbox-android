package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.ConversationComposerAttachmentDrafts
import com.lumenopen.lumenbox.app.ui.ImmersiveStreamingConversationScreen
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.PendingMessageDelivery
import com.lumenopen.lumenbox.conversation.PendingUploadProblem
import com.lumenopen.lumenbox.conversation.messageRoleFor
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PendingMessageOnDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun theChatOnlyOffersRetryWhenItCanHelp() {
        val delivery = mutableStateOf<PendingMessageDelivery?>(PendingMessageDelivery.Queued)
        val online = mutableStateOf(false)
        val loadState = mutableStateOf<ConversationLoad>(ConversationLoad.Offline)
        val hasHistory = mutableStateOf(true)
        val actions = mutableListOf<Pair<String, Boolean>>()
        var reloads = 0
        val drafts = ConversationComposerAttachmentDrafts("local-test")
        compose.runOnUiThread {
            compose.activity.setContent {
                ImmersiveStreamingConversationScreen(
                    conversationId = "chat",
                    composerAttachmentDrafts = drafts,
                    summary = null,
                    messages = if (hasHistory.value) listOf(CommittedMessage(
                        id = "pending:draft",
                        clientMessageId = "draft",
                        conversationId = "chat",
                        role = messageRoleFor("person"),
                        text = "Queue marker",
                        createdAt = "2026-12-08T12:00:00Z",
                        kind = "person",
                        pendingSend = true,
                        pendingDelivery = delivery.value,
                    )) else emptyList(),
                    pendingQuestions = emptyList(),
                    liveTurn = null,
                    agents = emptyList(),
                    templates = emptyList(),
                    skills = emptyList(),
                    skillStatus = null,
                    isHostReachable = online.value,
                    feedback = null,
                    load = loadState.value,
                    onRetry = { reloads++ },
                    onUndeliveredAction = { id, retry -> actions.add(id to retry) },
                    onBackToList = {},
                    onStopTurn = {},
                    onCardAction = { _, _ -> },
                    onSendPrompt = { _, _ -> },
                    onOpenDeliverableId = {},
                    onOpenQuestionInbox = {},
                )
            }
        }
        val retry = text(R.string.organisation_discovery_retry)
        val remove = text(R.string.conversation_remove_from_queue)
        val offlineBanner = compose.activity.getString(R.string.conversation_offline_banner)
        compose.onAllNodesWithText(offlineBanner).assertCountEquals(1)
        text(R.string.conversation_offline_load).assertDoesNotExist()
        text(R.string.conversation_message_queued).assertIsDisplayed()
        text(R.string.conversation_not_delivered).assertDoesNotExist()
        retry.assertDoesNotExist()
        remove.assertIsEnabled().performClick()

        compose.runOnIdle {
            online.value = true
            loadState.value = ConversationLoad.Loaded
            delivery.value = PendingMessageDelivery.Unconfirmed
        }
        text(R.string.conversation_offline_banner).assertDoesNotExist()
        text(R.string.conversation_delivery_unconfirmed).assertIsDisplayed()
        retry.assertDoesNotExist()

        compose.runOnIdle { delivery.value = PendingMessageDelivery.Failed(PendingUploadProblem.SOURCE_MISSING) }
        text(R.string.conversation_upload_source_missing).assertIsDisplayed()
        retry.assertDoesNotExist()

        compose.runOnIdle { delivery.value = PendingMessageDelivery.Failed(PendingUploadProblem.MODEL_NOT_CONFIGURED) }
        text(R.string.conversation_model_not_configured).assertIsDisplayed()
        retry.assertIsEnabled().performClick()

        compose.runOnIdle {
            online.value = false
            loadState.value = ConversationLoad.Offline
        }
        retry.assertDoesNotExist()
        compose.runOnIdle { hasHistory.value = false }
        text(R.string.conversation_offline_banner).assertDoesNotExist()
        text(R.string.conversation_offline_load).assertIsDisplayed()
        retry.assertIsEnabled().performClick()

        compose.runOnIdle {
            online.value = true
            loadState.value = ConversationLoad.Failed
        }
        text(R.string.conversation_load_failed).assertIsDisplayed()
        retry.assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(listOf("draft" to false, "draft" to true), actions)
            assertEquals(2, reloads)
        }
    }

    private fun text(resId: Int) = compose.onNodeWithText(compose.activity.getString(resId))
}
