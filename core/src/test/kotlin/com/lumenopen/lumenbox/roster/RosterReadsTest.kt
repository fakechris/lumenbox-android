package com.lumenopen.lumenbox.roster

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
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

            assertEquals(setOf("a-old"), found.main.keys)
            assertEquals("c-old", found.main.getValue("a-old").id)
            // Asked for once, although named twice (its list then takes a second page); its
            // conversation now stands with the rest.
            assertEquals(1, asked.count { it.startsWith("agentId=a-old&") && !it.contains("cursor=") })
            assertEquals("c-old", Roster.mainConversationOf(coordinator.readCachedConversations(), "a-old")?.id)
            // What was kept of the newest page is kept still.
            assertTrue(coordinator.readCachedConversations().any { it.id == "c-new" })
            // The agent whose list ended without one has none, and is neither found nor unresolved.
            assertTrue(found.unresolved.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a newest page that is not the whole list keeps a conversation read on a later page`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-roster-reads").toFile()
        try {
            val store = store(dir)
            val pages = mutableMapOf(
                "limit=50" to conversationPage(listOf(conversation("c-new", "a1")), nextCursor = "p2"),
                "limit=50&cursor=p2" to conversationPage(listOf(conversation("c-old", "a2", updatedAt = "2026-01-01T10:00:00Z"))),
            )
            var secondPageReads = true
            val coordinator = ConversationAndBoardCoordinator("c1", store, {
                ApiTransport { request ->
                    val query = request.path.removePrefix("/api/v1/conversations?")
                    if (!secondPageReads && query.contains("cursor=")) apiNotFound else ok(pages.getValue(query))
                }
            })
            coordinator.refreshConversationsPage()
            coordinator.refreshConversationsPage(cursor = "p2")
            assertEquals(listOf("c-new", "c-old"), coordinator.readCachedConversations().map { it.id })

            // The newest page again, and the page after it cannot be read this time.
            secondPageReads = false
            val read = coordinator.refreshConversationsPage()

            assertFalse(read.complete)
            // The conversation screen still finds the older conversation: its title, its desktop shortcut.
            assertEquals(listOf("c-new", "c-old"), read.conversations.map { it.id })

            // The newest page is the whole list: a conversation it does not show is gone.
            pages["limit=50"] = conversationPage(listOf(conversation("c-new", "a1")))
            secondPageReads = true
            assertEquals(listOf("c-new"), coordinator.refreshConversationsPage().conversations.map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `an agent whose list runs past every page read is not said to have no conversation`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-roster-reads").toFile()
        try {
            val store = store(dir)
            var transport: ApiTransport? = ApiTransport { request ->
                when {
                    request.path.contains("agentId=a-long") -> ok(conversationPage(listOf(conversation("k1", "a-long", kind = "chat")), nextCursor = "more"))
                    request.path.contains("agentId=a-none") -> ok(conversationPage(emptyList()))
                    else -> apiNotFound
                }
            }
            val coordinator = ConversationAndBoardCoordinator("c1", store, { transport })

            val ranOut = coordinator.findMainConversations(listOf("a-long", "a-none"), maxPages = 3)

            // Read as many pages as this phone will read and still not the end: neither found
            // nor known to have none. The one whose list ended has none.
            assertTrue(ranOut.main.isEmpty())
            assertEquals(setOf("a-long"), ranOut.unresolved)

            // An installation that has no such API: nothing is known — not that the agent has
            // no conversation — so a new one is not offered either.
            transport = ApiTransport { apiNotFound }
            val noApi = coordinator.findMainConversations(listOf("a-none"))
            assertTrue(noApi.main.isEmpty())
            assertEquals(setOf("a-none"), noApi.unresolved)

            // No way to ask at all: nothing is known for any of them.
            transport = null
            assertEquals(setOf("a-none"), coordinator.findMainConversations(listOf("a-none")).unresolved)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a pass over the list read to its end leaves out a conversation the pass did not see`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-roster-reads").toFile()
        try {
            val store = store(dir)
            val first = conversationPage(listOf(conversation("c-new", "a1")), nextCursor = "p2")
            val second = conversationPage(listOf(conversation("c-old", "a2", updatedAt = "2026-01-01T10:00:00Z")))
            var firstPage = conversationPage(listOf(conversation("c-gone", "a9")), nextCursor = "p2")
            val transport = ApiTransport { request ->
                when {
                    request.path.contains("agentId=a9") -> ok(conversationPage(listOf(conversation("c-kept", "a9"))))
                    request.path.contains("cursor=p2") -> ok(second)
                    else -> ok(firstPage)
                }
            }
            val coordinator = ConversationAndBoardCoordinator("c1", store, { transport })
            fun ids() = coordinator.readCachedConversations().map { it.id }
            // Kept from a read before this pass: a conversation the list no longer has.
            assertFalse(coordinator.refreshConversationsPage().complete)
            assertEquals(listOf("c-gone"), ids())

            firstPage = first
            assertFalse(coordinator.refreshConversationsPage().complete)
            // A page that is not the end of the list cannot say it is gone: what was kept stays.
            assertEquals(setOf("c-new", "c-gone"), ids().toSet())
            assertTrue(coordinator.refreshConversationsPage(cursor = "p2").complete)
            // The pass's last page: the list is exactly what the pass read.
            assertEquals(listOf("c-new", "c-old"), ids())

            // A later page read by a coordinator that does not remember the pass (the process
            // started again in between): it says only what it shows, and what was kept stays.
            coordinator.findMainConversations(listOf("a9"))
            assertEquals(setOf("c-new", "c-old", "c-kept"), ids().toSet())
            assertTrue(ConversationAndBoardCoordinator("c1", store, { transport }).refreshConversationsPage(cursor = "p2").complete)
            assertEquals(setOf("c-new", "c-old", "c-kept"), ids().toSet())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the roster's agents are read page by page`() = runTest {
        val dir = Files.createTempDirectory("lumenbox-roster-reads").toFile()
        try {
            val store = store(dir)
            val asked = mutableListOf<String>()
            val first = """{"items":[{"id":"a1","name":"A1","title":"t","boxId":"box_1","boxName":"Home","teams":[],"status":"idle","isHome":true,"hasDesktop":false}],"nextCursor":"p2"}"""
            val second = """{"items":[{"id":"a2","name":"A2","title":"t","boxId":"box_1","boxName":"Home","teams":[],"status":"idle","isHome":false}]}"""
            var transport: ApiTransport? = ApiTransport { request ->
                val query = request.path.removePrefix("/api/v1/agents?")
                asked += query
                when (query) {
                    "limit=50" -> ok(first.toByteArray(StandardCharsets.UTF_8))
                    "limit=50&cursor=p2" -> ok(second.toByteArray(StandardCharsets.UTF_8))
                    else -> TransportResponse(404, emptyMap(), ByteArray(0))
                }
            }
            val coordinator = LightManagementCoordinator(connectionId = "c1", store = store, transportProvider = { transport })

            val agents = coordinator.readAllAgents()!!

            // An agent beyond the first page is on the roster too.
            assertEquals(listOf("a1", "a2"), agents.map { it.id })
            assertEquals(listOf("limit=50", "limit=50&cursor=p2"), asked)
            // Said to have none: none. Not said: watched for, as the desktop viewer reads it.
            assertFalse(agents[0].hasDesktop)
            assertTrue(agents[1].hasDesktop)
            assertEquals(listOf("a1", "a2"), coordinator.readCachedAgents().map { it.id })

            // The list runs past as many pages as this phone will read: nothing is kept of half
            // a roster, and what was kept whole stays.
            val endless = ApiTransport { ok("""{"items":[{"id":"x","name":"X","title":"t","boxId":"box_1","boxName":"Home","teams":[],"status":"idle","isHome":false}],"nextCursor":"more"}""".toByteArray(StandardCharsets.UTF_8)) }
            transport = endless
            assertNull(coordinator.readAllAgents(maxPages = 3))
            assertEquals(listOf("a1", "a2"), coordinator.readCachedAgents().map { it.id })

            // The installation's own error on a later page is a failed read, not a short roster.
            transport = ApiTransport { request ->
                if (request.path.contains("cursor=")) {
                    TransportResponse(500, emptyMap(), """{"code":"internal","error":"later"}""".toByteArray(StandardCharsets.UTF_8))
                } else {
                    ok(first.toByteArray(StandardCharsets.UTF_8))
                }
            }
            assertThrows(ApiEnvelopeException::class.java) { runBlocking { coordinator.readAllAgents() } }
            assertEquals(listOf("a1", "a2"), coordinator.readCachedAgents().map { it.id })

            // No way to ask: what is kept is the roster.
            transport = null
            assertNull(coordinator.readAllAgents())
            assertEquals(listOf("a1", "a2"), coordinator.refreshAgents().map { it.id })
            assertNull(LightManagementCoordinator(connectionId = "c1", store = store, transportProvider = { null }).readAllAgents())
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

            val found = coordinator.findMainConversations(listOf("a-broken", "a-fine"))

            assertEquals(setOf("a-fine"), found.main.keys)
            // The agent that could not be read is not one without a conversation.
            assertEquals(setOf("a-broken"), found.unresolved)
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
