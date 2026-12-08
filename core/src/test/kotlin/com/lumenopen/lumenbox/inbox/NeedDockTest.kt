package com.lumenopen.lumenbox.inbox

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What a conversation's need dock shows (INV-2761): the items that stand in this conversation, in
 * the one order every list of what waits reads — the dock and the first-screen box cannot disagree
 * because both go through [NeedsYouOrdering].
 */
class NeedDockTest {
    @Test
    fun `an item of this conversation stands in the dock`() {
        val entries = NeedDock.entries(
            conversationId = "conv-a",
            agentId = "agent-1",
            items = listOf(dockItem(id = "here", conversationId = "conv-a", agentId = "agent-1")),
        )

        assertEquals(listOf("here"), entries.map { it.id })
    }

    @Test
    fun `an item of another conversation does not stand here, even of the same agent`() {
        val entries = NeedDock.entries(
            conversationId = "conv-a",
            agentId = "agent-1",
            items = listOf(dockItem(id = "elsewhere", conversationId = "conv-b", agentId = "agent-1")),
        )

        assertTrue(entries.isEmpty())
    }

    @Test
    fun `an item with no conversation stands in its agent's dock`() {
        val entries = NeedDock.entries(
            conversationId = "conv-a",
            agentId = "agent-1",
            items = listOf(dockItem(id = "agent-only", conversationId = null, agentId = "agent-1")),
        )

        assertEquals(listOf("agent-only"), entries.map { it.id })
    }

    @Test
    fun `an item with neither conversation nor agent is the list's, not a dock's`() {
        assertTrue(
            NeedDock.entries(
                conversationId = "conv-a",
                agentId = "agent-1",
                items = listOf(dockItem(id = "orphan", conversationId = null, agentId = null)),
            ).isEmpty(),
        )
        assertTrue(
            NeedDock.entries(
                conversationId = "conv-a",
                agentId = null,
                items = listOf(dockItem(id = "agent-only", conversationId = null, agentId = "agent-1")),
            ).isEmpty(),
        )
    }

    @Test
    fun `the dock reads the same order as the box and the list`() {
        val items = listOf(
            dockItem(id = "rest", kind = "exception", conversationId = "conv-a"),
            dockItem(id = "question", kind = "question", conversationId = "conv-a"),
            dockItem(id = "approval", kind = "approval", conversationId = "conv-a"),
            dockItem(id = "other-conversation", kind = "approval", conversationId = "conv-b"),
        )

        val entries = NeedDock.entries(conversationId = "conv-a", agentId = "agent-1", items = items)

        assertEquals(
            NeedsYouOrdering.sorted(items.filter { it.conversationId == "conv-a" }).map { it.id },
            entries.map { it.id },
        )
        assertEquals(listOf("approval", "question", "rest"), entries.map { it.id })
    }

    @Test
    fun `the dock shows the tightest of what stands here, and nothing when nothing does`() {
        val items = listOf(
            dockItem(id = "question", kind = "question", conversationId = "conv-a"),
            dockItem(id = "approval", kind = "approval", conversationId = "conv-a"),
        )

        assertEquals("approval", NeedDock.tightest("conv-a", "agent-1", items)?.id)
        assertNull(NeedDock.tightest("conv-a", "agent-1", emptyList()))
    }

    @Test
    fun `the card a row asked for by name is the one shown, while it still stands here`() {
        // A confirmation ranks before a question; the row the person tapped was the question's.
        val items = listOf(
            dockItem(id = "approval", kind = "approval", conversationId = "conv-a"),
            dockItem(id = "question", kind = "question", conversationId = "conv-a", deadline = "2026-12-07T09:00:00Z"),
        )

        assertEquals("approval", NeedDock.cardOf("conv-a", "agent-1", items)?.id)
        assertEquals("question", NeedDock.cardOf("conv-a", "agent-1", items, askedForItemId = "question")?.id)
        // Asked for an item that is not in this conversation (it was answered since): the tightest.
        assertEquals("approval", NeedDock.cardOf("conv-a", "agent-1", items, askedForItemId = "gone")?.id)
        assertNull(NeedDock.cardOf("conv-b", "agent-1", items, askedForItemId = "question"))
    }
}
