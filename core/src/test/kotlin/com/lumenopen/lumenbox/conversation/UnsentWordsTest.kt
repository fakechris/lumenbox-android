package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.OutboundActionDraft
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.nio.file.Files
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import kotlinx.coroutines.test.runTest

class UnsentWordsTest {
    private val root: File = Files.createTempDirectory("unsent-words").toFile()
    private val store = InstallationStore(InMemoryKeyStoreVault(), root).apply {
        for (id in listOf("acme", "lab")) {
            addConnection(InstallationConnection(id, "conn-$id", InstallationConnection.Kind.ORGANISATION, id, "https://$id.example"))
        }
    }
    private var host: ApiTransport? = null
    private val chat = ConversationAndBoardCoordinator("acme", store, { host })

    @AfterEach fun clean() { root.deleteRecursively() }

    private fun count(id: String = "acme") = UnsentWords.count(store, id)

    @Test
    fun `what waits is counted for its own installation, and no longer once it went`() = runTest {
        assertEquals(0, count())
        chat.sendMessageWithAttachments("chat", "One", explicitClientMessageId = "one")
        chat.sendMessageWithAttachments("chat", "Two", explicitClientMessageId = "two")
        store.openOfflineStore("acme").enqueueOutboundAction(
            OutboundActionDraft("key", "answer", "decision", "/api/v1/inbox/1/answer", "{}", 0),
        )
        assertEquals(3, count())
        assertEquals(0, count("lab"))

        // The first is taken by the server, the second refused: a refused one is still only here.
        host = ApiTransport { request ->
            val body = when {
                request.path == "/api/v1/me" -> """{"id":"person"}"""
                request.method == "GET" -> """{"items":[]}"""
                "One" in String(request.body ?: ByteArray(0)) ->
                    """{"messageId":"m1","clientMessageId":"one","conversationId":"chat","acceptedAt":"2026-12-01T10:01:00Z"}"""
                else -> return@ApiTransport TransportResponse(409, body = """{"code":"fork-read-only","error":"Read-only chat"}""".toByteArray())
            }
            TransportResponse(200, body = body.toByteArray())
        }
        chat.flushPendingConversationsQueue()
        assertEquals(2, count())
    }

    @Test
    fun `an installation that is gone or does not open holds nothing up`() {
        assertEquals(0, count("nobody"))
    }
}
