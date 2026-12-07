package com.lumenopen.lumenbox.roster

import com.lumenopen.lumenbox.inbox.NeedsYouOrdering
import com.lumenopen.lumenbox.inbox.dockItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * What waits on the person over every installation (INV-2760): the box and the badge count it,
 * in the order the tab shows it too, and an installation this phone cannot reach is named, not
 * counted.
 */
class NeedsYouTotalsTest {
    private val items = listOf(
        dockItem("rest", kind = "exception", deadline = "2026-11-28T09:00:00Z"),
        dockItem("question-late", kind = "question", deadline = "2026-11-28T12:00:00Z"),
        dockItem("question-soon", kind = "question", deadline = "2026-11-28T08:00:00Z"),
        dockItem("approval-late", kind = "approval", deadline = "2026-11-28T12:00:00Z"),
        dockItem("approval-soon", kind = "approval", deadline = "2026-11-28T08:00:00Z"),
    )

    @Test
    fun `the box and the tab read one order`() {
        val totals = NeedsYouTotals.ofOne("org", "Work", items)

        assertEquals(NeedsYouOrdering.sorted(items).map { it.id }, totals.entries.map { it.item.id })
        assertEquals(listOf("approval-soon", "approval-late", "question-soon", "question-late", "rest"), totals.entries.map { it.item.id })
    }

    @Test
    fun `the box shows three and says how many more there are`() {
        val totals = NeedsYouTotals.ofOne("org", "Work", items)

        assertEquals(5, totals.count)
        assertEquals(listOf("approval-soon", "approval-late", "question-soon"), totals.tightest.map { it.item.id })
        assertEquals(2, totals.more)
        assertEquals(0, NeedsYouTotals.ofOne("org", "Work", items.take(3)).more)
        assertEquals(0, NeedsYouTotals.ofOne("org", "Work", emptyList()).count)
        assertEquals(emptyList<NeedsYouEntry>(), NeedsYouTotals.ofOne("org", "Work", emptyList()).tightest)
    }

    @Test
    fun `every installation that can be reached is counted, each thing with where it came from`() {
        val totals = NeedsYouTotals.of(
            listOf(
                InstallationNeedsYou("work", "Work", reachable = true, items = listOf(items[4], items[2])),
                InstallationNeedsYou("home", "Home", reachable = true, items = listOf(items[3])),
            ),
        )

        assertEquals(3, totals.count)
        assertEquals(listOf("Work" to "approval-soon", "Home" to "approval-late", "Work" to "question-soon"), totals.entries.map { it.installationName to it.item.id })
        assertEquals(emptyList<String>(), totals.unreachable)
    }

    @Test
    fun `an installation that cannot be reached is not counted, and is named`() {
        val totals = NeedsYouTotals.of(
            listOf(
                InstallationNeedsYou("work", "Work", reachable = true, items = listOf(items[2])),
                InstallationNeedsYou("home", "Home", reachable = false, items = listOf(items[4], items[3])),
            ),
        )

        assertEquals(1, totals.count)
        assertEquals(listOf("question-soon"), totals.entries.map { it.item.id })
        assertEquals(listOf("Home"), totals.unreachable)
    }

    @Test
    fun `between two that rank the same the installation that comes first still does`() {
        val totals = NeedsYouTotals.of(
            listOf(
                InstallationNeedsYou("first", "First", reachable = true, items = listOf(dockItem("f1", kind = "question"), dockItem("f2", kind = "question"))),
                InstallationNeedsYou("second", "Second", reachable = true, items = listOf(dockItem("s1", kind = "question"))),
            ),
        )

        assertEquals(listOf("f1", "f2", "s1"), totals.entries.map { it.item.id })
    }
}
