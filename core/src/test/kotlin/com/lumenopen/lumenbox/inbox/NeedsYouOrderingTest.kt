package com.lumenopen.lumenbox.inbox

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The one order of what waits on the person (INV-2761, shared with the first-screen box of
 * INV-2760): confirmations first, then questions, then the rest; inside a level what has a
 * deadline comes first, the sooner before the later; what stands equal keeps the order it came in.
 */
class NeedsYouOrderingTest {
    @Test
    fun `confirmations come first, then questions, then the rest`() {
        val items = listOf(
            dockItem(id = "rest", kind = "exception"),
            dockItem(id = "question", kind = "question"),
            dockItem(id = "approval", kind = "approval"),
            dockItem(id = "outbox", kind = "outbox"),
            dockItem(id = "paused", kind = "paused"),
        )

        assertEquals(
            listOf("approval", "outbox", "question", "rest", "paused"),
            NeedsYouOrdering.sorted(items).map { it.id },
        )
    }

    @Test
    fun `a paused chain is something to know about, not a question to answer now`() {
        assertEquals(NeedsYouOrdering.Level.REST, NeedsYouOrdering.levelOf(dockItem(id = "p", kind = "paused")))
        assertEquals(NeedsYouOrdering.Level.QUESTION, NeedsYouOrdering.levelOf(dockItem(id = "q", kind = "question")))
        assertEquals(NeedsYouOrdering.Level.CONFIRMATION, NeedsYouOrdering.levelOf(dockItem(id = "a", kind = "approval")))
        assertEquals(NeedsYouOrdering.Level.CONFIRMATION, NeedsYouOrdering.levelOf(dockItem(id = "o", kind = "outbox")))
    }

    @Test
    fun `within a level the sooner deadline stands first`() {
        val items = listOf(
            dockItem(id = "late", kind = "question", deadline = "2026-11-28T12:00:00Z"),
            dockItem(id = "soon", kind = "question", deadline = "2026-11-28T10:00:00Z"),
        )

        assertEquals(listOf("soon", "late"), NeedsYouOrdering.sorted(items).map { it.id })
    }

    @Test
    fun `what has a deadline stands before what has none`() {
        val items = listOf(
            dockItem(id = "none", kind = "question"),
            dockItem(id = "clocked", kind = "question", deadline = "2026-11-28T23:00:00Z"),
        )

        assertEquals(listOf("clocked", "none"), NeedsYouOrdering.sorted(items).map { it.id })
    }

    @Test
    fun `a level beats a deadline`() {
        val items = listOf(
            dockItem(id = "question-with-a-deadline", kind = "question", deadline = "2026-11-28T09:00:00Z"),
            dockItem(id = "approval-without", kind = "approval"),
        )

        assertEquals(
            listOf("approval-without", "question-with-a-deadline"),
            NeedsYouOrdering.sorted(items).map { it.id },
        )
    }

    @Test
    fun `what stands equal keeps the order it came in`() {
        val items = listOf(
            dockItem(id = "first", kind = "question"),
            dockItem(id = "second", kind = "question"),
            dockItem(id = "third", kind = "question"),
        )

        assertEquals(listOf("first", "second", "third"), NeedsYouOrdering.sorted(items).map { it.id })
        assertEquals(listOf("first", "second", "third"), NeedsYouOrdering.sorted(items.reversed().reversed()).map { it.id })
    }

    @Test
    fun `the tightest is the first in the order, and nothing waits on an empty list`() {
        val items = listOf(
            dockItem(id = "rest", kind = "secret"),
            dockItem(id = "tightest", kind = "approval"),
        )

        assertEquals("tightest", NeedsYouOrdering.tightest(items)?.id)
        assertNull(NeedsYouOrdering.tightest(emptyList()))
    }

    @Test
    fun `a deadline that cannot be read is no deadline`() {
        assertNull(parseInstantOrNull("not-a-time"))
        assertNull(parseInstantOrNull(""))
        assertNull(parseInstantOrNull(null))
        assertEquals(
            NeedsYouOrdering.Level.QUESTION,
            NeedsYouOrdering.rankOf(dockItem(id = "q", kind = "question")).level,
        )
        assertNull(NeedsYouOrdering.rankOf(dockItem(id = "q", kind = "question")).deadline)
    }
}
