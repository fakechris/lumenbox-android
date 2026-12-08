package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.Work
import com.lumenopen.lumenbox.generated.models.WorkChange
import com.lumenopen.lumenbox.generated.models.WorkChangePage
import com.lumenopen.lumenbox.generated.models.WorkPage
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.OffsetDateTime

/**
 * The two reads a task's detail stands on (`INV-2762`): everything under one top-level work, asked
 * for by it and not kept as if it were the whole list, and the history in the order the server
 * sends it — oldest first, so the story reads down the page.
 */
class WorkReadsTest {
    private val at = OffsetDateTime.parse("2026-12-07T10:00:00Z")

    private fun store(tmpDir: File): InstallationStore = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store")).also { store ->
        store.addConnection(
            InstallationConnection(
                id = "org-a",
                connId = "c_a",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Roster Corp",
                serverOriginOrRelayUrl = "https://a.lumenbox.example",
            ),
        )
    }

    private fun child(): Work = Work(
        id = "w_child",
        title = "Write the notes",
        state = "doing",
        topLevelId = "w_top",
        waitsOnMe = false,
        deliverableIds = emptyList(),
        createdAt = at,
        updatedAt = at,
        parentId = "w_top",
    )

    @Test
    fun `the breakdown is asked for by the top-level work, and is not kept as the whole list`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-work-top-level").toFile()
        try {
            val store = store(tmpDir)
            val requests = mutableListOf<TransportRequest>()
            val transport = ApiTransport { request ->
                requests += request
                TransportResponse(
                    200,
                    emptyMap(),
                    LumenBoxJson.default.encodeToString(WorkPage.serializer(), WorkPage(items = listOf(child())))
                        .toByteArray(StandardCharsets.UTF_8),
                )
            }
            val coordinator = ConversationAndBoardCoordinator(connectionId = "org-a", store = store, transportProvider = { transport })

            val breakdown = coordinator.refreshWorkItems(topLevelId = "w_top")

            assertEquals("/api/v1/work?limit=50&topLevelId=w_top", requests.single().path)
            assertEquals("w_child", breakdown.single().id)
            assertEquals("w_top", breakdown.single().parentId)
            // Read offline, the same installation has nothing cached: a part of the list never stands in for all of it.
            val offline = ConversationAndBoardCoordinator(connectionId = "org-a", store = store, transportProvider = { null })
            assertTrue(offline.refreshWorkItems().isEmpty())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `the whole list is kept, and asked for without the top level`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-work-all").toFile()
        try {
            val store = store(tmpDir)
            val requests = mutableListOf<TransportRequest>()
            val transport = ApiTransport { request ->
                requests += request
                TransportResponse(
                    200,
                    emptyMap(),
                    LumenBoxJson.default.encodeToString(WorkPage.serializer(), WorkPage(items = listOf(child())))
                        .toByteArray(StandardCharsets.UTF_8),
                )
            }
            val coordinator = ConversationAndBoardCoordinator(connectionId = "org-a", store = store, transportProvider = { transport })
            coordinator.refreshWorkItems()

            assertEquals("/api/v1/work?limit=50", requests.single().path)
            val offline = ConversationAndBoardCoordinator(connectionId = "org-a", store = store, transportProvider = { null })
            assertEquals("w_child", offline.refreshWorkItems().single().id)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `the history comes in the order the server sends it, oldest first`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-work-history").toFile()
        try {
            val store = store(tmpDir)
            val requests = mutableListOf<TransportRequest>()
            val asked = WorkChange(at = at.minusHours(2), byKind = "person", byName = "Chris", state = "open", note = "Please do this")
            val started = WorkChange(at = at.minusHours(1), byKind = "agent", byName = "Nova", state = "doing")
            val transport = ApiTransport { request ->
                requests += request
                TransportResponse(
                    200,
                    emptyMap(),
                    LumenBoxJson.default.encodeToString(WorkChangePage.serializer(), WorkChangePage(items = listOf(asked, started)))
                        .toByteArray(StandardCharsets.UTF_8),
                )
            }
            val coordinator = ConversationAndBoardCoordinator(connectionId = "org-a", store = store, transportProvider = { transport })

            val history = coordinator.getWorkHistory("w_top")

            assertEquals("/api/v1/work/w_top/history?limit=50", requests.single().path)
            assertEquals(listOf(asked, started), history)
            assertEquals("open", history.first().state)
            assertEquals("Please do this", history.first().note)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
