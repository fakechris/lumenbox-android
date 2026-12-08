package com.lumenopen.lumenbox.roster

import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import com.lumenopen.lumenbox.inbox.dockItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The roster of the agents (INV-2760): each row says the one thing that can be said about its
 * agent, and the ones to look at first come first — what waits on the person, then what is
 * working, then what changed, then the rest — without jumping under the thumb.
 */
class RosterTest {
    private fun agent(id: String, status: String = "idle", teams: List<String> = emptyList(), title: String? = null) =
        AgentDesktopSummary(id = id, name = id.uppercase(), title = title, status = status, hasDesktop = false, teams = teams)

    private fun conversation(id: String, agentId: String, kind: String? = "main", updatedAt: String? = null, running: Boolean = false) =
        ConversationSummary(id = id, title = id, agentId = agentId, kind = kind, updatedAt = updatedAt, running = running)

    @Test
    fun `a row says what waits, then what works, then what changed, then nothing — and comes in that order`() {
        val rows = Roster.rows(
            RosterInput(
                agents = listOf(agent("idle"), agent("news"), agent("working", status = "working"), agent("waiting")),
                conversations = listOf(conversation("c-news", "news", updatedAt = "2026-12-07T10:00:00Z")),
                inbox = listOf(dockItem("q1", agentId = "waiting")),
                doing = emptyMap(),
                lastOpened = mapOf("c-news" to "2026-12-07T09:00:00Z"),
            ),
        )

        assertEquals(listOf("waiting", "working", "news", "idle"), rows.map { it.agentId })
        assertEquals(
            listOf(
                AgentAttention.WAITING_FOR_YOU,
                AgentAttention.WORKING,
                AgentAttention.HAS_NEWS,
                AgentAttention.IDLE,
            ),
            rows.map { it.attention },
        )
    }

    @Test
    fun `an agent that both waits on the person and is working is one that waits`() {
        val (row) = Roster.rows(
            RosterInput(agents = listOf(agent("both", status = "working")), conversations = emptyList(), inbox = listOf(dockItem("q1", agentId = "both"))),
        )
        assertEquals(AgentAttention.WAITING_FOR_YOU, row.attention)
        assertEquals(1, row.waiting)
    }

    @Test
    fun `it is working when the server says so, when something it does is under way, or when its conversation is`() {
        fun attention(vararg rows: AgentDesktopSummary, doing: Map<String, Int> = emptyMap(), conversations: List<ConversationSummary> = emptyList()) =
            Roster.rows(RosterInput(agents = rows.toList(), doing = doing, conversations = conversations)).single().attention

        assertEquals(AgentAttention.WORKING, attention(agent("by-status", status = "working")))
        assertEquals(AgentAttention.WORKING, attention(agent("by-doing"), doing = mapOf("by-doing" to 2)))
        assertEquals(AgentAttention.WORKING, attention(agent("by-running"), conversations = listOf(conversation("c", "by-running", running = true))))
        assertEquals(AgentAttention.IDLE, attention(agent("by-nothing"), doing = mapOf("by-nothing" to 0)))
    }

    @Test
    fun `something new is read against when the person last opened the conversation`() {
        assertTrue(Roster.hasNews("2026-12-07T10:00:00Z", "2026-12-07T09:00:00Z"))
        assertFalse(Roster.hasNews("2026-12-07T09:00:00Z", "2026-12-07T10:00:00Z"))
        assertFalse(Roster.hasNews("2026-12-07T10:00:00Z", "2026-12-07T10:00:00Z"))
        // Never opened, or a time that cannot be read: nothing says it is new.
        assertFalse(Roster.hasNews("2026-12-07T10:00:00Z", null))
        assertFalse(Roster.hasNews(null, "2026-12-07T09:00:00Z"))
        assertFalse(Roster.hasNews("yesterday", "2026-12-07T09:00:00Z"))

        val (neverOpened) = Roster.rows(
            RosterInput(
                agents = listOf(agent("a")),
                conversations = listOf(conversation("c", "a", updatedAt = "2026-12-07T10:00:00Z")),
            ),
        )
        assertEquals(AgentAttention.IDLE, neverOpened.attention)
    }

    @Test
    fun `within one attention the conversation that changed last comes first, and equals keep their order`() {
        val rows = Roster.rows(
            RosterInput(
                agents = listOf(agent("older", status = "working"), agent("newer", status = "working"), agent("same-b", status = "working"), agent("same-a", status = "working"), agent("none", status = "working")),
                conversations = listOf(
                    conversation("c1", "older", updatedAt = "2026-12-01T00:00:00Z"),
                    conversation("c2", "newer", updatedAt = "2026-12-03T00:00:00Z"),
                    conversation("c3", "same-b", updatedAt = "2026-12-02T00:00:00Z"),
                    conversation("c4", "same-a", updatedAt = "2026-12-02T00:00:00Z"),
                ),
            ),
        )

        assertEquals(listOf("newer", "same-b", "same-a", "older", "none"), rows.map { it.agentId })
        assertEquals("2026-12-03T00:00:00Z", rows.first().updatedAt)
        assertNull(rows.last().updatedAt)
    }

    @Test
    fun `a row opens the agent's main conversation, the one that changed last`() {
        val rows = Roster.rows(
            RosterInput(
                agents = listOf(agent("with-main"), agent("without-main")),
                conversations = listOf(
                    conversation("main-old", "with-main", updatedAt = "2026-12-01T00:00:00Z"),
                    conversation("main-new", "with-main", updatedAt = "2026-12-02T00:00:00Z"),
                    conversation("chat", "with-main", kind = "chat", updatedAt = "2026-12-05T00:00:00Z"),
                    conversation("other-thread", "without-main", kind = "other"),
                ),
            ),
        )

        assertEquals("main-new", rows.first { it.agentId == "with-main" }.mainConversationId)
        assertNull(rows.first { it.agentId == "without-main" }.mainConversationId)
    }

    @Test
    fun `what waits is counted per agent, and a thing with no agent is nobody's`() {
        val rows = Roster.rows(
            RosterInput(
                agents = listOf(agent("a"), agent("b")),
                inbox = listOf(dockItem("1", agentId = "a"), dockItem("2", agentId = "a"), dockItem("3", agentId = "b"), dockItem("nobody")),
            ),
        )
        assertEquals(mapOf("a" to 2, "b" to 1), rows.associate { it.agentId to it.waiting })
    }

    @Test
    fun `the teams are offered each once, in order`() {
        val rows = Roster.rows(
            RosterInput(
                agents = listOf(agent("a", teams = listOf("release", "platform")), agent("b", teams = listOf("release")), agent("c", teams = listOf("", "alpha"))),
            ),
        )
        assertEquals(listOf("alpha", "platform", "release"), Roster.teams(rows))
        assertEquals(listOf("release", "platform"), rows.first { it.agentId == "a" }.teams)
    }

    @Test
    fun `a row carries what the roster shows beside the name`() {
        val (row) = Roster.rows(
            RosterInput(
                agents = listOf(AgentDesktopSummary(id = "a", name = "Nova", title = "release manager", status = "idle", hasDesktop = true)),
                doing = mapOf("a" to 3),
            ),
        )
        assertEquals("Nova", row.name)
        assertEquals("release manager", row.title)
        assertTrue(row.hasDesktop)
        assertEquals(3, row.doing)
    }
}
