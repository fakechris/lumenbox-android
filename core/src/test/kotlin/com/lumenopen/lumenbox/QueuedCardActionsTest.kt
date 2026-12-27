package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.OutboundActionDraft
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Whether a card's action waits in the outbox (`INV-2964`): what the conversation page asks, with what it
 * asks of prompts and of drafts, before it says that the outbox is saved and nothing carries it.
 */
class QueuedCardActionsTest {
    private val root = Files.createTempDirectory("lumenbox-card-actions").toFile()
    private val store = InstallationStore(InMemoryKeyStoreVault(), File(root, "store"))

    init {
        store.addConnection(
            InstallationConnection(
                id = "org-cards",
                connId = "c_cards",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Cards Corp",
                serverOriginOrRelayUrl = "https://cards.lumenbox.example",
            ),
        )
    }

    @AfterEach
    fun removeRoot() {
        root.deleteRecursively()
    }

    @Test
    fun `a card's action pressed with no way to send it waits in the outbox, and is said of until it is sent`() = runTest {
        val sent = mutableListOf<String>()
        var online: ApiTransport? = null
        val coordinator = ConversationAndBoardCoordinator(connectionId = "org-cards", store = store, transportProvider = { online })
        assertFalse(coordinator.hasQueuedCardActions(), "nothing was pressed")

        val context = Json.parseToJsonElement("""{"builds":["b"],"notify":true,"batch":7}""").jsonObject
        coordinator.submitShowUiCardAction("conv_1", "card_1", "ship", context, "card_test")
        assertTrue(coordinator.acceptedCardActions.value.isEmpty())
        assertTrue(coordinator.hasQueuedCardActions(), "pressed with no way to send it: it waits")

        online = ApiTransport { req ->
            sent += req.path
            assertEquals(context.toString(), Json.parseToJsonElement(req.body!!.decodeToString()).jsonObject["contextJson"]!!.jsonPrimitive.content)
            TransportResponse(statusCode = 200, body = "{}".toByteArray())
        }
        coordinator.flushPendingConversationsQueue()
        assertEquals(setOf("card_test"), coordinator.acceptedCardActions.value)
        assertFalse(coordinator.hasQueuedCardActions(), "sent: nothing waits")
        assertEquals(listOf("/api/v1/conversations/conv_1/card-actions"), sent, "sent once, to the card's conversation")
    }

    @Test
    fun `another kind of action waiting in the outbox is not a card's`() = runTest {
        store.openOfflineStore("org-cards").enqueueOutboundAction(
            OutboundActionDraft(
                idempotencyKey = "k-1",
                clientMessageId = "approval:ap-1",
                kind = "tool_approval",
                path = "/api/v1/approvals/ap-1",
                payloadJson = "{}",
                enqueuedAtEpochMillis = 0L,
            ),
        )

        assertFalse(
            ConversationAndBoardCoordinator(connectionId = "org-cards", store = store, transportProvider = { null }).hasQueuedCardActions(),
            "an approval waiting is the inbox's to carry, not a card's",
        )
    }

    @Test
    fun `an installation that is not on this phone has nothing waiting`() = runTest {
        assertFalse(
            ConversationAndBoardCoordinator(connectionId = "org-elsewhere", store = store, transportProvider = { null }).hasQueuedCardActions(),
            "no store of its own to look in: nothing of it is waiting",
        )
    }
}
