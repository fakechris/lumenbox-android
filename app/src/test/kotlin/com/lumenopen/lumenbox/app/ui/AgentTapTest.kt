package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.conversation.MainConversations
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import com.lumenopen.lumenbox.roster.AgentAttention
import com.lumenopen.lumenbox.roster.RosterRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A tap on an agent of the roster: its conversation, a new one, a lookup first, or a notice (INV-2760). */
class AgentTapTest {
    private val row = RosterRow("a1", "A", null, emptyList(), false, AgentAttention.IDLE, 0, null, null, null)
    private val main = ConversationSummary(id = "c-main", title = "Main", agentId = "a1", kind = "main")

    @Test
    fun `an agent with a main conversation opens it, whatever is remembered`() {
        assertEquals(AgentTap.Open("c-main"), nextAgentTap(row.copy(mainConversationId = "c-main"), unresolved = emptySet()))
        assertEquals(AgentTap.Open("c-main"), nextAgentTap(row.copy(mainConversationId = "c-main"), unresolved = setOf("a1")))
    }

    @Test
    fun `one known to have no main conversation starts a new one`() {
        assertEquals(AgentTap.StartNew, nextAgentTap(row, unresolved = emptySet()))
    }

    @Test
    fun `one whose lookup was never finished is looked up first, not offered a new conversation`() {
        assertEquals(AgentTap.LookUpAgain, nextAgentTap(row, unresolved = setOf("a1")))
    }

    @Test
    fun `looked up, and found`() {
        assertEquals(AgentTap.Open("c-main"), nextAgentTap(row, unresolved = setOf("a1"), lookup = MainConversations(mapOf("a1" to main), emptySet())))
    }

    @Test
    fun `looked up to its end without one, so a new conversation is offered`() {
        assertEquals(AgentTap.StartNew, nextAgentTap(row, unresolved = setOf("a1"), lookup = MainConversations(emptyMap(), emptySet())))
    }

    @Test
    fun `still not finished after looking again, so it is said and nothing is offered`() {
        assertEquals(AgentTap.SayNotLookedUp, nextAgentTap(row, unresolved = setOf("a1"), lookup = MainConversations(emptyMap(), setOf("a1"))))
    }

    @Test
    fun `offline, an agent not known either way is said so, and nothing is asked`() {
        // Going offline does not establish that the agent has no conversation.
        assertEquals(AgentTap.SayNotLookedUp, nextAgentTap(row, unresolved = setOf("a1"), canLookUp = false))
    }

    @Test
    fun `offline, one known to have none still starts a new conversation`() {
        assertEquals(AgentTap.StartNew, nextAgentTap(row, unresolved = emptySet(), canLookUp = false))
    }

    @Test
    fun `a lookup's result applies only if the person went nowhere else meanwhile`() {
        val before = listOf(null, "CONVERSATIONS")
        assertTrue(lookupStillApplies(before, listOf(null, "CONVERSATIONS")))
        // Another conversation opened, another tab: the later choice stands.
        assertFalse(lookupStillApplies(before, listOf("c-b", "CONVERSATIONS")))
        assertFalse(lookupStillApplies(before, listOf(null, "MATTERS")))
    }

    @Test
    fun `found by the read, though the lookup itself names none`() {
        val read = row.copy(mainConversationId = "c-main")

        assertEquals(AgentTap.Open("c-main"), nextAgentTap(read, unresolved = emptySet(), lookup = MainConversations(emptyMap(), emptySet())))
    }
}

/** Where the desktop viewer starts, and what it waits for (INV-2760). */
class DesktopViewerStartTest {
    private fun agent(id: String, hasDesktop: Boolean = true) = AgentDesktopSummary(id = id, name = id, hasDesktop = hasDesktop)
    private val agents = listOf(agent("a-none", hasDesktop = false), agent("a-desktop"), agent("a-last"))

    @Test
    fun `the agent asked for and held here is selected at once, and nothing waits`() {
        assertEquals(DesktopViewerStart(selected = "a-none", askedForLater = null), desktopViewerStart("a-none", agents))
    }

    @Test
    fun `the agent asked for and not held here is waited for`() {
        assertEquals(DesktopViewerStart(selected = "a-desktop", askedForLater = "a-later"), desktopViewerStart("a-later", agents))
    }

    @Test
    fun `with nothing asked for, the first agent with a desktop, and with no agent, nothing`() {
        assertEquals(DesktopViewerStart(selected = "a-desktop", askedForLater = null), desktopViewerStart(null, agents))
        assertEquals(DesktopViewerStart(selected = "a-none", askedForLater = "a-later"), desktopViewerStart("a-later", listOf(agent("a-none", hasDesktop = false))))
        assertEquals(DesktopViewerStart(selected = null, askedForLater = "a-later"), desktopViewerStart("a-later", emptyList()))
        assertNull(desktopViewerStart(null, emptyList()).selected)
    }
}
