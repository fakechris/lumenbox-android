package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.Work
import com.lumenopen.lumenbox.generated.models.WorkPage
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.OffsetDateTime

/** The breakdown of a task, read page by page (`INV-2762`): a task with more than a page of sub-tasks is shown whole. */
class WorkUnderReadTest {
    private val now = OffsetDateTime.parse("2026-12-07T10:00:00Z")

    private fun work(id: String) =
        Work(id = id, title = id, state = "open", topLevelId = "top", waitsOnMe = false, deliverableIds = emptyList(), createdAt = now, updatedAt = now)

    private fun page(ids: List<String>, nextCursor: String? = null): TransportResponse = TransportResponse(
        200,
        emptyMap(),
        LumenBoxJson.default.encodeToString(WorkPage.serializer(), WorkPage(items = ids.map(::work), nextCursor = nextCursor))
            .toByteArray(StandardCharsets.UTF_8),
    )

    @Test
    fun `every page of one task's sub-tasks is read, and the list of work is left alone`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-work-under").toFile()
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
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "c1",
                store = store,
                transportProvider = {
                    ApiTransport { request ->
                        val query = request.path.removePrefix("/api/v1/work?")
                        asked += query
                        if (query.contains("cursor=p2")) page(listOf("w3")) else page(listOf("w1", "w2"), nextCursor = "p2")
                    }
                },
            )

            val read = coordinator.readWorkUnder("top")

            assertEquals(listOf("w1", "w2", "w3"), read.items.map { it.id })
            assertTrue(read.complete)
            assertEquals(listOf("topLevelId=top&limit=50", "topLevelId=top&limit=50&cursor=p2"), asked)
            // One task's tree is not the list of work: nothing of it was kept there.
            assertTrue(coordinator.readCachedWorkItems().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a page that cannot be read ends the breakdown with what was read before it`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-work-under").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(dir, "store"))
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "c1",
                store = store,
                transportProvider = {
                    ApiTransport { request ->
                        if (request.path.contains("cursor=p2")) {
                            TransportResponse(404, emptyMap(), "{\"code\":\"api-not-found\",\"error\":\"no such API\"}".toByteArray(StandardCharsets.UTF_8))
                        } else {
                            page(listOf("w1"), nextCursor = "p2")
                        }
                    }
                },
            )

            assertEquals(listOf("w1"), coordinator.readWorkUnder("top").items.map { it.id })
            // Half a tree is not said to be the tree.
            assertFalse(coordinator.readWorkUnder("top").complete)
        } finally {
            dir.deleteRecursively()
        }
    }
}
