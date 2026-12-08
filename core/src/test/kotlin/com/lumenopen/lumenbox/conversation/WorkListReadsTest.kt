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

/** The work list and a task's history read to their last pages, and said whole or not (`INV-2762`). */
class WorkListReadsTest {
    private val now = OffsetDateTime.parse("2026-12-07T10:00:00Z")

    private fun store(dir: File) =
        InstallationStore(InMemoryKeyStoreVault(), File(dir, "store")).also { store ->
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

    private fun work(id: String, state: String = "open", topLevelId: String = "top-a") =
        Work(id = id, title = id, state = state, topLevelId = topLevelId, waitsOnMe = false, deliverableIds = emptyList(), createdAt = now, updatedAt = now)

    private fun ok(body: ByteArray) = TransportResponse(200, emptyMap(), body)

    private fun workPage(ids: List<String>, nextCursor: String? = null) = ok(
        LumenBoxJson.default.encodeToString(WorkPage.serializer(), WorkPage(items = ids.map { work(it) }, nextCursor = nextCursor))
            .toByteArray(StandardCharsets.UTF_8),
    )

    private fun changePage(ids: List<String>, nextCursor: String? = null) = ok(
        LumenBoxJson.default.encodeToString(
            WorkChangePage.serializer(),
            WorkChangePage(
                items = ids.map { id -> WorkChange(at = now, byKind = "person", byName = "Dee", state = "open", note = id) },
                nextCursor = nextCursor,
            ),
        ).toByteArray(StandardCharsets.UTF_8),
    )

    @Test
    fun `the work list is read to its last page, and kept whole`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-work-list").toFile()
        try {
            val store = store(dir)
            val asked = mutableListOf<String>()
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "c1",
                store = store,
                transportProvider = {
                    ApiTransport { request ->
                        val query = request.path.removePrefix("/api/v1/work?")
                        asked += query
                        if (query.contains("cursor=p2")) workPage(listOf("w3")) else workPage(listOf("w1", "w2"), nextCursor = "p2")
                    }
                },
            )

            val read = coordinator.readAllWorkItems()

            // A task on the second page is on the list too.
            assertEquals(listOf("w1", "w2", "w3"), read.items.map { it.id })
            assertTrue(read.complete)
            assertEquals(listOf("limit=50", "limit=50&cursor=p2"), asked)
            assertEquals(listOf("w1", "w2", "w3"), coordinator.readCachedWorkItems().map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a page the installation cannot give leaves the list short, and says so`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-work-list").toFile()
        try {
            val store = store(dir)
            var transport: ApiTransport? = ApiTransport { request ->
                if (request.path.contains("cursor=p2")) {
                    TransportResponse(404, emptyMap(), """{"code":"api-not-found","error":"no such API"}""".toByteArray(StandardCharsets.UTF_8))
                } else {
                    workPage(listOf("w1"), nextCursor = "p2")
                }
            }
            val coordinator = ConversationAndBoardCoordinator("c1", store, { transport })

            val short = coordinator.readAllWorkItems()

            assertEquals(listOf("w1"), short.items.map { it.id })
            assertFalse(short.complete)
            // Nothing half is kept as the list.
            assertTrue(coordinator.readCachedWorkItems().isEmpty())
            // The list runs past as many pages as this phone will read.
            val endless = ApiTransport { workPage(listOf("w1"), nextCursor = "more") }
            transport = endless
            assertFalse(coordinator.readAllWorkItems(maxPages = 3).complete)
            // No way to ask: what was kept is handed back, and said not whole.
            transport = null
            val cached = coordinator.readAllWorkItems()
            assertTrue(cached.items.isEmpty())
            assertFalse(cached.complete)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `what was kept is asked for one task's tree too`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-work-list").toFile()
        try {
            val store = store(dir)
            var transport: ApiTransport? = ApiTransport {
                ok(
                    LumenBoxJson.default.encodeToString(
                        WorkPage.serializer(),
                        WorkPage(items = listOf(work("root-a", topLevelId = "top-a"), work("child-a", topLevelId = "top-a"), work("child-b", topLevelId = "top-b"))),
                    ).toByteArray(StandardCharsets.UTF_8),
                )
            }
            val coordinator = ConversationAndBoardCoordinator("c1", store, { transport })
            coordinator.refreshWorkItems()

            // The installation cannot be asked: the tree asked for is the tree given.
            transport = null
            assertEquals(listOf("root-a", "child-a"), coordinator.refreshWorkItems(topLevelId = "top-a").map { it.id })
            assertEquals(listOf("child-b"), coordinator.refreshWorkItems(topLevelId = "top-b").map { it.id })
            // Unasked, everything kept is given.
            assertEquals(3, coordinator.refreshWorkItems().size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a task's history is read to its last change, and says so when it is not`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-work-history").toFile()
        try {
            val store = store(dir)
            var transport: ApiTransport? = ApiTransport { request ->
                if (request.path.contains("cursor=p2")) changePage(listOf("c3")) else changePage(listOf("c1", "c2"), nextCursor = "p2")
            }
            val coordinator = ConversationAndBoardCoordinator("c1", store, { transport })

            val read = coordinator.readAllWorkHistory("w")

            // Oldest first, and the last change last.
            assertEquals(listOf("c1", "c2", "c3"), read.changes.map { it.note })
            assertTrue(read.complete)
            // The installation has no such API: nothing is said to have happened, nor not to have.
            transport = ApiTransport { TransportResponse(404, emptyMap(), """{"code":"api-not-found","error":"no such API"}""".toByteArray(StandardCharsets.UTF_8)) }
            val missing = coordinator.readAllWorkHistory("w")
            assertTrue(missing.changes.isEmpty())
            assertFalse(missing.complete)
            // No way to ask.
            transport = null
            assertFalse(coordinator.readAllWorkHistory("w").complete)
        } finally {
            dir.deleteRecursively()
        }
    }
}
