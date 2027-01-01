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
import androidx.compose.ui.test.performTextClearance
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.ConversationComposerAttachmentDrafts
import com.lumenopen.lumenbox.app.ui.ImmersiveStreamingConversationScreen
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.PendingMessageDelivery
import com.lumenopen.lumenbox.conversation.PendingUploadProblem
import com.lumenopen.lumenbox.conversation.messageRoleFor
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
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

    @Test
    fun lostResponseReconcilesOnRestartAndRefusedTextReturnsToComposer() {
        val root = Files.createTempDirectory("delivery").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, root)
            store.addConnection(InstallationConnection("org", "conn", InstallationConnection.Kind.ORGANISATION,
                "Example", "https://lumenbox.example"))
            var posts = 0
            var visible = false
            fun response(body: String) = TransportResponse(200, body = body.toByteArray())
            val transport = ApiTransport { request ->
                when {
                    request.path == "/api/v1/me" -> response("""{"id":"person"}""")
                    request.method == "GET" && visible -> response("""
                        {"items":[{"id":"record","kind":"person","text":"Check report","conversationId":"chat",
                        "at":"2026-12-01T10:00:00Z","sentIds":["v1-8a86d6161e9b67163520338dd60783a658005de6"]}]}
                    """)
                    request.method == "GET" -> response("""{"items":[]}""")
                    ++posts == 1 -> throw IOException("Lost reply")
                    posts == 2 -> response("""
                        {"messageId":"sent","clientMessageId":"offline","conversationId":"chat","acceptedAt":"2026-12-01T10:01:00Z"}
                    """)
                    else -> TransportResponse(409, body =
                        """{"code":"fork-read-only","error":"Read-only chat"}""".toByteArray())
                }
            }
            runBlocking {
                ConversationAndBoardCoordinator("org", store, { transport })
                    .sendMessageWithAttachments("chat", "Check report", explicitClientMessageId = "draft")
            }
            var connected = false
            val chat = ConversationAndBoardCoordinator("org", InstallationStore(vault, root), { if (connected) transport else null })
            val messages = mutableStateOf(chat.readCachedMessages("chat"))
            val drafts = ConversationComposerAttachmentDrafts("org")
            compose.runOnUiThread {
                compose.activity.setContent {
                    ImmersiveStreamingConversationScreen(
                        conversationId = "chat", composerAttachmentDrafts = drafts, summary = null,
                        conversationCoordinator = chat, messages = messages.value, pendingQuestions = emptyList(),
                        liveTurn = null, agents = emptyList(), templates = emptyList(), skills = emptyList(),
                        skillStatus = null, isHostReachable = connected, feedback = null, load = ConversationLoad.Loaded,
                        onRetry = {}, onBackToList = {}, onStopTurn = {}, onCardAction = { _, _ -> },
                        onSendPrompt = { _, _ -> }, onOpenDeliverableId = {}, onOpenQuestionInbox = {},
                        onUndeliveredAction = { id, retry ->
                            check(!retry)
                            runBlocking { chat.deleteUndeliveredMessage("chat", id) }
                            messages.value = chat.readCachedMessages("chat")
                        },
                    )
                }
            }
            text(R.string.conversation_delivery_unconfirmed).assertIsDisplayed()
            runBlocking { chat.sendMessageWithAttachments("chat", "Second", explicitClientMessageId = "offline") }
            messages.value = chat.readCachedMessages("chat")
            text(R.string.conversation_message_queued).assertIsDisplayed()
            visible = true
            connected = true
            runBlocking {
                assertEquals(2, chat.flushPendingConversationsQueue())
                messages.value = chat.refreshConversationMessages("chat")
            }
            assertEquals(2, posts)
            assertEquals(2, messages.value.size)
            text(R.string.conversation_delivery_unconfirmed).assertDoesNotExist()
            text(R.string.conversation_message_accepted).assertIsDisplayed()
            runBlocking {
                chat.sendMessageWithAttachments("chat", "Revise", explicitClientMessageId = "refused")
                assertEquals(0, chat.flushPendingConversationsQueue())
            }
            messages.value = chat.readCachedMessages("chat")
            compose.onNodeWithText("Read-only chat").assertIsDisplayed()
            text(R.string.conversation_edit_refused).performClick()
            compose.waitUntil(5_000) { messages.value.none { it.pendingSend } }
            text(R.string.conversation_message_refused).assertDoesNotExist()
            compose.onNodeWithText("Revise").assertIsDisplayed()
            // What stands in the composer is counted before the account is left, and only while it stands there.
            compose.runOnIdle { assertEquals(1, drafts.count) }
            compose.onNodeWithText("Revise").performTextClearance()
            compose.runOnIdle { assertEquals(0, drafts.count) }
            assertEquals(3, posts)
            assertEquals(0, chat.pendingPromptCount())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun text(resId: Int) = compose.onNodeWithText(compose.activity.getString(resId))
}
