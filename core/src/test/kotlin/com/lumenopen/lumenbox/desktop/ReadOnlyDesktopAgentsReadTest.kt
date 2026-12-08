package com.lumenopen.lumenbox.desktop

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/** The agents the desktop viewer offers: every page of the installation's list (INV-2760). */
class ReadOnlyDesktopAgentsReadTest {
    private fun page(ids: List<String>, nextCursor: String? = null): ByteArray {
        val items = ids.joinToString(",") { """{"id":"$it","name":"$it","boxId":"box_1","boxName":"Home","teams":[],"status":"idle","isHome":false,"hasDesktop":true}""" }
        val next = nextCursor?.let { ""","nextCursor":"$it"""" }.orEmpty()
        return """{"items":[$items]$next}""".toByteArray(StandardCharsets.UTF_8)
    }

    private fun ok(body: ByteArray) = TransportResponse(200, emptyMap(), body)

    @Test
    fun `the desktop viewer's agents are read page by page`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-desktop-agents").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(dir, "store")).also { store ->
                store.addConnection(
                    InstallationConnection(
                        id = "c1",
                        connId = "conn-c1",
                        kind = InstallationConnection.Kind.ORGANISATION,
                        displayName = "One",
                        serverOriginOrRelayUrl = "https://one.lumenbox.example",
                    ),
                )
            }
            val asked = mutableListOf<String>()
            val first = page(listOf("a1"), nextCursor = "p2")
            var transport: ApiTransport? = ApiTransport { request ->
                asked += request.path.removePrefix("/api/v1/agents?")
                when {
                    request.path.endsWith("?limit=50") -> ok(first)
                    request.path.endsWith("&cursor=p2") -> ok(page(listOf("a2")))
                    else -> TransportResponse(404, emptyMap(), ByteArray(0))
                }
            }
            val coordinator = ReadOnlyDesktopSessionCoordinator(
                connectionId = "c1",
                store = store,
                transportProvider = { transport },
                streamOpenerProvider = { null },
            )

            // An agent beyond the first page is among those the viewer offers.
            assertEquals(listOf("a1", "a2"), coordinator.refreshAgents().map { it.id })
            assertEquals(listOf("limit=50", "limit=50&cursor=p2"), asked)

            // A later page the installation cannot give fails the read: half a list is not taken
            // for the whole, and nothing is kept of it.
            transport = ApiTransport { request ->
                if (request.path.contains("cursor=")) {
                    TransportResponse(500, emptyMap(), """{"code":"internal","error":"later"}""".toByteArray(StandardCharsets.UTF_8))
                } else {
                    ok(first)
                }
            }
            assertThrows(ApiEnvelopeException::class.java) { runBlocking { coordinator.refreshAgents() } }
            assertEquals(listOf("a1", "a2"), coordinator.readCachedAgents().map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }
}
