package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.ConversationComposerAttachmentDrafts
import com.lumenopen.lumenbox.app.ui.ConversationsSection
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.LiveSseConnector
import com.lumenopen.lumenbox.conversation.SseFrame
import com.lumenopen.lumenbox.relay.TransportPathMode
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ConversationCompletionOnDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun stopAndCompletionOverrideStaleSummaryWithoutStoppingTheNextTurn() {
        exerciseConversation(upgrade = false)
    }

    @Test
    fun relayUpgradeCatchesUpAndStreamsNextTurnWithoutReopening() {
        exerciseConversation(upgrade = true)
    }

    private fun exerciseConversation(upgrade: Boolean) {
        val directory = File(compose.activity.cacheDir, UUID.randomUUID().toString())
        val installationId = "completion-test"
        val store = InstallationStore(InMemoryKeyStoreVault(), directory)
        store.addConnection(InstallationConnection(
            id = installationId,
            connId = "test",
            kind = InstallationConnection.Kind.PERSONAL_MAC,
            displayName = "Test",
            serverOriginOrRelayUrl = "https://relay.example.test",
        ))
        val relay = Channel<SseFrame>(Channel.UNLIMITED)
        val direct = Channel<SseFrame>(Channel.UNLIMITED)
        var frames = relay
        val session = mutableStateOf(PersonalMacSessionState.Online(
            installationId, "Test", "device", TransportPathMode.RELAY,
            "wss://relay.example.test", emptyList(), "2026-01-01T00:00:00Z",
        ))
        val subscriptions = mutableListOf<TransportPathMode>()
        var replies = "[]"
        var stopRequests = 0
        val transport = ApiTransport { request ->
            val json = when (request.path.substringBefore('?')) {
                "/api/v1/changes" -> """{"items":[],"durableSeq":0,"hasMore":false,"reset":false}"""
                "/api/v1/conversations" -> """{"items":[{"id":"c1","agentId":"a1","agentName":"Ada","kind":"main","title":"Chat","running":true,"canWrite":true}]}"""
                "/api/v1/conversations/c1/messages" -> """{"items":$replies}"""
                "/api/v1/conversations/c1/stop" -> {
                    check(request.method == "POST")
                    stopRequests += 1
                    """{"conversationId":"c1","stopped":true,"at":"2026-01-01T00:00:00Z"}"""
                }
                else -> """{"items":[]}"""
            }
            TransportResponse(statusCode = 200, body = json.toByteArray())
        }
        val coordinator = ConversationAndBoardCoordinator(
            connectionId = installationId,
            store = store,
            transportProvider = { transport },
            sseConnectorProvider = { LiveSseConnector { _, _, _ ->
                subscriptions += session.value.mode
                frames.receiveAsFlow()
            } },
        )
        val drafts = ConversationComposerAttachmentDrafts(installationId)
        fun send(data: String) = check(frames.trySend(SseFrame(data = data)).isSuccess)
        fun turn(state: String, id: String) =
            send("""{"kind":"turn","turn":{"state":"$state","turnId":"$id"}}""")
        fun reply(index: Int, text: String) =
            """{"id":"m$index","conversationId":"c1","kind":"agent","at":"2026-01-01T00:00:0${index}Z","text":"$text"}"""
        val stop = compose.onNodeWithText(compose.activity.getString(R.string.conversation_stop))
        val firstReply = "The first reply."
        val secondReply = "The second reply."
        try {
            compose.runOnUiThread {
                compose.activity.setContent {
                    ConversationsSection(
                        connectionId = installationId,
                        isOnline = true,
                        personalSession = session.value,
                        coordinator = coordinator,
                        selectedConversationId = "c1",
                        onSelectConversationId = { _, _ -> },
                        pendingQuestions = emptyList(),
                        composerAttachmentDrafts = drafts,
                        onOpenQuestionInbox = {},
                        onOpenDeliverableId = {},
                        onReconnect = {},
                    )
                }
            }
            compose.runOnIdle {
                send("""{"kind":"turn_snapshot","turnSnapshot":{"activeTurnId":"first"}}""")
            }
            stop.assertIsDisplayed()
            compose.runOnIdle {
                replies = "[${reply(1, firstReply)}]"
                if (upgrade) {
                    // The reply committed between transports, without a live message frame.
                    frames = direct
                    session.value = session.value.copy(mode = TransportPathMode.DIRECT, selectedUrl = "wss://direct.example.test")
                } else {
                    turn("ended", "first")
                }
            }
            if (upgrade) {
                compose.onNodeWithText(firstReply).assertIsDisplayed()
                compose.runOnIdle {
                    check(subscriptions == listOf(TransportPathMode.RELAY, TransportPathMode.DIRECT))
                    relay.close()
                    send("""{"kind":"turn_snapshot","turnSnapshot":{"activeTurnId":null}}""")
                }
                compose.onNodeWithText(compose.activity.getString(R.string.conversation_stream_disconnected)).assertDoesNotExist()
            }
            compose.onNodeWithText(firstReply).assertIsDisplayed()
            stop.assertDoesNotExist()

            compose.runOnIdle {
                turn("started", "second")
                turn("ended", "first")
                send("""{"kind":"text","text":{"turnId":"second","delta":"$secondReply"}}""")
            }
            compose.onNodeWithText(secondReply).assertIsDisplayed()
            stop.assertIsDisplayed()
            compose.runOnIdle {
                replies = "[${reply(1, firstReply)},${reply(2, secondReply)}]"
                turn("ended", "second")
            }
            compose.onNodeWithText(firstReply).assertIsDisplayed()
            compose.onNodeWithText(secondReply).assertIsDisplayed()
            stop.assertDoesNotExist()

            compose.runOnIdle {
                send("""{"kind":"turn_snapshot","turnSnapshot":{"activeTurnId":"stop-before-draft"}}""")
            }
            stop.assertIsDisplayed()
            compose.runOnIdle { check(coordinator.liveTurns.value["c1"] == null) }
            stop.performClick()
            stop.assertDoesNotExist()
            compose.runOnIdle { check(stopRequests == 1) }

            compose.runOnIdle {
                turn("started", "after-stop")
                send("""{"kind":"text","text":{"turnId":"after-stop","delta":"Reply after stop."}}""")
            }
            compose.onNodeWithText("Reply after stop.").assertIsDisplayed()
            stop.assertIsDisplayed()
        } finally {
            compose.runOnUiThread { compose.activity.setContent {} }
            relay.close()
            direct.close()
            directory.deleteRecursively()
        }
    }
}
