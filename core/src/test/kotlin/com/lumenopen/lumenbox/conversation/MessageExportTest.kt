package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class MessageExportTest {
    private val first = """{"id":"m_a","kind":"person","text":"•••"}"""
    private val last = """{"id":"m_b","kind":"agent","text":"Hello 你好"}"""
    private fun ok(items: String) = TransportResponse(200, body = """{"items":[$items]}""".toByteArray())
    private val requests = mutableListOf<TransportRequest>()
    private var response = ok("$first,$last")
    private val transport = ApiTransport { requests.add(it); response }

    @Test
    fun freshReadPreservesHostOrderAndRejectsAnyChangeOrLossOfAccess(@TempDir directory: File) = runTest {
        var live: ApiTransport? = transport
        val coordinator = ConversationAndBoardCoordinator("test", InstallationStore(InMemoryKeyStoreVault(), directory), { live })
        val preview = coordinator.previewMessageExport("c/a", listOf("m_b", "m_a"))
        assertEquals(listOf("•••", "Hello 你好"), preview.items.map { it.text })
        preview.confirm()
        assertEquals(2, requests.size)
        requests.forEach {
            assertEquals("POST", it.method)
            assertEquals("/api/v1/conversations/c%2Fa/message-export", it.path)
            assertNull(it.idempotencyKey)
            assertTrue(it.headers.getValue("Cache-Control").contains("no-store"))
            assertEquals("""{"messageIds":["m_b","m_a"]}""", it.body!!.decodeToString())
        }
        for (changed in listOf("$last,$first", "$first,$last".replace("Hello", "Hi"), "$first,$last".replace("agent", "person"))) {
            response = ok(changed)
            assertTrue(runCatching { preview.confirm() }.exceptionOrNull() is ExportChanged)
        }
        for (status in listOf(401, 403, 404, 429, 500)) {
            response = TransportResponse(status)
            assertTrue(runCatching { preview.confirm() }.isFailure)
        }
        live = null
        assertTrue(runCatching { preview.confirm() }.isFailure)
    }

    @Test
    fun rejectsInvalidSelectionAndUntrustedResponses() = runTest {
        for (ids in listOf(emptyList(), listOf("m_a", "m_a"), listOf("pending"), (1..51).map { "m_$it" })) {
            assertTrue(runCatching { transport.readMessageExport("/", ids) }.isFailure)
        }
        assertTrue(requests.isEmpty())
        for (items in listOf(first, "$first,$first", "$first,$last,$last", "$first,$last".replace("agent", "notice"),
            "$first,$last".replace("m_b", "m_c"), "null", "$first,$last".replace("Hello 你好", ""))) {
            response = ok(items)
            assertTrue(runCatching { transport.readMessageExport("/", listOf("m_a", "m_b")) }.isFailure)
        }
    }
}
