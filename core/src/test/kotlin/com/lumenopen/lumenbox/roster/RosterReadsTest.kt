package com.lumenopen.lumenbox.roster

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.generated.models.Conversation
import com.lumenopen.lumenbox.generated.models.ConversationPage
import com.lumenopen.lumenbox.generated.models.Work
import com.lumenopen.lumenbox.generated.models.WorkPage
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.OffsetDateTime

/**
 * What the roster reads from the installation (INV-2760): a list read that says whether it is the
 * whole list, the main conversations a page did not show, and a count that follows every page or
 * says it cannot stand.
 */
class RosterReadsTest {
    private val now = OffsetDateTime.parse("2026-12-07T10:00:00Z")

    private fun store(dir: File): InstallationStore =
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

    private fun conversation(id: String, agentId: String, kind: String = "main", updatedAt: String = "2026-12-07T10:00:00Z") =
        Conversation(
            id = id,
            agentId = agentId,
            agentName = agentId,
            kind = kind,
            title = id,
            running = false,
            canWrite = true,
            updatedAt = OffsetDateTime.parse(updatedAt),
        )

    private fun conversationPage(items: List<Conversation>, nextCursor: String? = null): ByteArray =
        LumenBoxJson.default.encodeToString(ConversationPage.serializer(), ConversationPage(items = items, nextCursor = nextCursor))
            .toByteArray(StandardCharsets.UTF_8)

    private fun work(id: String, agentId: String?, state: String = "doing") =
        Work(
            id = id,
            title = id,
            state = state,
            topLevelId = id,
            waitsOnMe = false,
            deliverableIds = emptyList(),
            createdAt = now,
            updatedAt = now,
            agentId = agentId,
        )

    private fun workPage(items: List<Work>, nextCursor: String? = null): ByteArray =
        LumenBoxJson.default.encodeToString(WorkPage.serializer(), WorkPage(items = items, nextCursor = nextCursor))
            .toByteArray(StandardCharsets.UTF_8)

    private val apiNotFound = TransportResponse(404, emptyMap(), "{\"code\":\"api-not-found\",\"error\":\"no such API\"}".toByteArray(StandardCharsets.UTF_8))

    private fun ok(body: ByteArray) = TransportResponse(200, emptyMap(), body)

    @Test
    fun `a short page is the whole list, a page with a cursor is not`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-roster-reads").toFile()
        try {
            val store = store(dir)
            var page = conversationPage(listOf(conversation("c-new", "a1")))
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "c1",
                store = store,
                transportProvider = { ApiTransport { ok(page) } },
            )

            assertTrue(coordinator.refreshConversationsPage().complete)

            page = conversationPage(listOf(conversation("c-new", "a1")), nextCursor = "p2")
            val read = coordinator.refreshConversationsPage()

            assertFalse(read.complete)
            assertEquals(listOf("c-new"), read.conversations.map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a page read to its end makes the kept list whole`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-roster-reads").toFile()
        try {
            val store = store(dir)
            val pages = mapOf(
                "limit=50" to conversationPage(listOf(conversation("c-new", "a1")), nextCursor = "p2"),
                "limit=50&cursor=p2" to conversationPage(listOf(conversation("c-old", "a2")), nextCursor = null),
            )
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "c1",
                store = store,
                transportProvider = {
                    ApiTransport { request -> ok(pages.getValue(request.path.removePrefix("/api/v1/conversations?"))) }
                },
            )

            assertFalse(coordinator.refreshConversationsPage().complete)
            val read = coordinator.refreshConversationsPage(cursor = "p2")

            assertTrue(read.complete)
            assertEquals(listOf("c-new", "c-old"), read.conversations.map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `what is cached says nothing about being whole`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-roster-reads").toFile()
        try {
            val store = store(dir)
            var transport: ApiTransport? = ApiTransport { ok(conversationPage(listOf(conversation("c-new", "a1")))) }
            val coordinator = ConversationAndBoardCoordinator("c1", store, { transport })

            assertTrue(coordinator.refreshConversationsPage().complete)
            transport = null
            val cached = coordinator.refreshConversationsPage()

            assertFalse(cached.complete)
            assertEquals(listOf("c-new"), cached.conversations.map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a page the installation cannot give leaves what is cached, and says nothing about being whole`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-roster-reads").toFile()
        try {
            val store = store(dir)
            var transport: ApiTransport? = ApiTransport { ok(conversationPage(listOf(conversation("c-new", "a1")))) }
            val coordinator = ConversationAndBoardCoordinator("c1", store, { transport })
            coordinator.refreshConversationsPage()

            transport = ApiTransport { apiNotFound }
            val cached = coordinator.refreshConversationsPage(requireConnection = true)

            assertFalse(cached.complete)
            assertEquals(listOf("c-new"), cached.conversations.map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `an agent whose conversation is older than the newest page is asked for by name`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-roster-reads").toFile()
        try {
            val store = store(dir)
            val asked = mutableListOf<String>()
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "c1",
                store = store,
                transportProvider = {
                    ApiTransport { request ->
                        val query = request.path.removePrefix("/api/v1/conversations?")
                        asked += query
                        when {
                            // The list's newest page: somebody else's conversations, and more after them.
                            !query.contains("agentId=") -> ok(conversationPage(listOf(conversation("c-new", "a1")), nextCursor = "p2"))
                            // The agent's own conversations: an outside chat that changed last, then its own.
                            query.contains("agentId=a-old") && query.contains("cursor=a2") ->
                                ok(conversationPage(listOf(conversation("c-old", "a-old", updatedAt = "2026-01-01T10:00:00Z"))))
                            query.contains("agentId=a-old") ->
                                ok(conversationPage(listOf(conversation("k-old", "a-old", kind = "chat")), nextCursor = "a2"))
                            else -> ok(conversationPage(emptyList()))
                        }
                    }
                },
            )

            coordinator.refreshConversationsPage()
            assertNull(Roster.mainConversationOf(coordinator.readCachedConversations(), "a-old"))

            val found = coordinator.findMainConversations(listOf("a-old", "a-none", "a-old"))

            assertEquals(setOf("a-old"), found.keys)
            assertEquals("c-old", found.getValue("a-old").id)
            // Asked for once, although named twice (its list then takes a second page); its
            // conversation now stands with the rest.
            assertEquals(1, asked.count { it.startsWith("agentId=a-old&") && !it.contains("cursor=") })
            assertEquals("c-old", Roster.mainConversationOf(coordinator.readCachedConversations(), "a-old")?.id)
            // What was kept of the newest page is kept still.
            assertTrue(coordinator.readCachedConversations().any { it.id == "c-new" })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `an agent that cannot be read does not stop the others`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-roster-reads").toFile()
        try {
            val store = store(dir)
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "c1",
                store = store,
                transportProvider = {
                    ApiTransport { request ->
                        when {
                            request.path.contains("agentId=a-broken") -> throw IOException("timeout")
                            request.path.contains("agentId=a-fine") -> ok(conversationPage(listOf(conversation("c-fine", "a-fine"))))
                            else -> ok(conversationPage(emptyList()))
                        }
                    }
                },
            )

            assertEquals(setOf("a-fine"), coordinator.findMainConversations(listOf("a-broken", "a-fine")).keys)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the doing count follows every page`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-roster-reads").toFile()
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
                        if (query.contains("cursor=p2")) {
                            ok(workPage(listOf(work("w3", "a1"), work("w4", null))))
                        } else {
                            ok(workPage(listOf(work("w1", "a1"), work("w2", "a2")), nextCursor = "p2"))
                        }
                    }
                },
            )

            // Only work under way was asked for, page by page; work that is nobody's is not counted.
            assertEquals(mapOf("a1" to 2, "a2" to 1), coordinator.countDoingByAgent())
            assertEquals(listOf("state=doing&limit=50", "state=doing&limit=50&cursor=p2"), asked)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a count that cannot stand is no number`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-roster-reads").toFile()
        try {
            val store = store(dir)
            var transport: ApiTransport? = null
            val coordinator = ConversationAndBoardCoordinator("c1", store, { transport })

            // No way to ask.
            assertNull(coordinator.countDoingByAgent())
            // The installation does not have the API.
            transport = ApiTransport { apiNotFound }
            assertNull(coordinator.countDoingByAgent())
            // The list runs past as many pages as this phone will read.
            val endless = ApiTransport { TransportResponse(200, emptyMap(), workPage(listOf(work("w1", "a1")), nextCursor = "next")) }
            transport = endless
            assertNull(coordinator.countDoingByAgent(maxPages = 3))
            // The installation answered with its own error: that is a failed read, not an empty one.
            transport = ApiTransport { TransportResponse(500, emptyMap(), "{\"code\":\"internal\",\"error\":\"later\"}".toByteArray(StandardCharsets.UTF_8)) }
            assertThrows(ApiEnvelopeException::class.java) { runBlocking { coordinator.countDoingByAgent() } }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a work page that cannot be read does not hand what is done back as under way`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-roster-reads").toFile()
        try {
            val store = store(dir)
            var transport: ApiTransport? = ApiTransport {
                ok(workPage(listOf(work("w-doing", "a1", state = "doing"), work("w-done", "a1", state = "done"))))
            }
            val coordinator = ConversationAndBoardCoordinator("c1", store, { transport })
            assertEquals(2, coordinator.refreshWorkItems().size)

            transport = ApiTransport { apiNotFound }

            // Asked for what is under way and handed the cache instead: only what is under way.
            assertEquals(listOf("w-doing"), coordinator.refreshWorkItems(stateFilter = "doing").map { it.id })
            assertEquals(listOf("w-done"), coordinator.refreshWorkItems(stateFilter = "done", agentId = "a1").map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }
}
