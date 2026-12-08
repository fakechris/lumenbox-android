package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.generated.models.DeliverableRef
import com.lumenopen.lumenbox.generated.models.Work
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime

/**
 * The task list and a task's breakdown (`INV-2762`): the six states of the contract and what the
 * person owes, the list by 欠我的 / 全部 and by agent, and the tree of what was made for what —
 * with the three fields the contract carries and the phone had dropped.
 */
class WorkListTest {
    private val at = OffsetDateTime.parse("2026-12-07T10:00:00Z")

    private val items = listOf(
        workItem("w_top", agentId = "agent-1", agentName = "Nova", waitsOnMe = true, waitKind = "review", createdAt = "2026-12-01T09:00:00Z"),
        workItem("w_child_1", agentId = "agent-1", agentName = "Nova", parentId = "w_top", createdAt = "2026-12-02T09:00:00Z"),
        workItem("w_child_2", agentId = "agent-2", agentName = "Ora", parentId = "w_top", waitsOnMe = true, waitKind = "question", createdAt = "2026-12-01T18:00:00Z"),
        workItem("w_grandchild", parentId = "w_child_2", createdAt = "2026-12-03T09:00:00Z"),
        workItem("w_other", agentId = "agent-2", agentName = "Ora", waitsOnMe = true, waitKind = "close-proposal", createdAt = "2026-12-04T09:00:00Z"),
    )

    @Test
    fun `the six states are the contract's, and anything else is kept as it came`() {
        assertEquals(
            listOf("open", "doing", "blocked", "review", "done", "dropped"),
            WorkStateKind.entries.map { it.wireName },
        )
        for (kind in WorkStateKind.entries) {
            assertEquals(OpenEnum.Known(kind, kind.wireName), WorkStateKind.fromWire(kind.wireName))
        }
        assertEquals(OpenEnum.Other("archived"), WorkStateKind.fromWire("archived"))
    }

    @Test
    fun `the list shows what the person owes on by default, and everything when asked`() {
        assertEquals(listOf("w_top", "w_child_2", "w_other"), WorkList.rows(items).map { it.id })
        assertEquals(items, WorkList.rows(items, filter = WorkFilter.ALL))
        assertEquals(listOf("w_top", "w_child_2", "w_other"), WorkList.rows(items, filter = WorkFilter.OWES_ME).map { it.id })
    }

    @Test
    fun `the list shows one agent's, owing or not`() {
        assertEquals(listOf("w_top"), WorkList.rows(items, agentId = "agent-1").map { it.id })
        assertEquals(listOf("w_top", "w_child_1"), WorkList.rows(items, filter = WorkFilter.ALL, agentId = "agent-1").map { it.id })
        assertEquals(items, WorkList.rows(items, filter = WorkFilter.ALL, agentId = " "))
        assertEquals(
            listOf(WorkAgent("agent-1", "Nova"), WorkAgent("agent-2", "Ora")),
            WorkList.agents(items),
        )
    }

    @Test
    fun `what the person owes is read by the contract's names, and a name not known yet is kept`() {
        assertEquals(OpenEnum.Known(WaitKind.QUESTION, "question"), WaitKind.of("question"))
        assertEquals(OpenEnum.Known(WaitKind.CLOSE_PROPOSAL, "close-proposal"), WaitKind.of("close-proposal"))
        assertEquals(OpenEnum.Known(WaitKind.REAUTHORIZE, "reauthorize"), WaitKind.of("reauthorize"))
        assertEquals(OpenEnum.Known(WaitKind.FLAGGED, "flagged"), WaitKind.of("flagged"))
        assertEquals(OpenEnum.Known(WaitKind.NUDGED, "nudged"), WaitKind.of("nudged"))
        assertEquals(OpenEnum.Known(WaitKind.WAITING, "waiting"), WaitKind.of("waiting"))
        assertEquals(OpenEnum.Known(WaitKind.REVIEW, "review"), WaitKind.of("review"))
        assertEquals(OpenEnum.Other("sign-off"), WaitKind.of("sign-off"))
        assertNull(WaitKind.of(null))
        assertNull(WaitKind.of("  "))
    }

    @Test
    fun `what was made for a task hangs under it, oldest first`() {
        val tree = WorkTree.of(items[0], items)

        assertEquals("w_top", tree.work.id)
        assertEquals(listOf("w_child_2", "w_child_1"), tree.children.map { it.work.id })
        assertEquals(listOf("w_grandchild"), tree.children[0].children.map { it.work.id })
        assertTrue(tree.children[1].children.isEmpty())
    }

    @Test
    fun `the forest stands what was made for nothing else on top, and drops nothing`() {
        val forest = WorkTree.forest(items)

        assertEquals(listOf("w_top", "w_other"), forest.map { it.work.id })
        assertEquals(listOf("w_child_2", "w_child_1"), forest[0].children.map { it.work.id })
        assertEquals(items.size, count(forest))
    }

    @Test
    fun `a task whose parent is not in the list stands on top rather than vanishing`() {
        val orphans = listOf(items[1], items[3])

        assertEquals(listOf("w_child_1", "w_grandchild"), WorkTree.forest(orphans).map { it.work.id })
    }

    @Test
    fun `a ring of parents is cut where it is met`() {
        val ring = listOf(
            workItem("r_a", parentId = "r_b", createdAt = "2026-12-01T09:00:00Z"),
            workItem("r_b", parentId = "r_a", createdAt = "2026-12-02T09:00:00Z"),
        )

        // Both stand on top, neither under the other: nothing lost, nothing twice.
        val forest = WorkTree.forest(ring)
        assertEquals(listOf("r_a", "r_b"), forest.map { it.work.id })
        assertTrue(forest.all { it.children.isEmpty() })
        assertEquals(2, count(forest))
    }

    @Test
    fun `a task that names itself as its parent is one task`() {
        val forest = WorkTree.forest(listOf(workItem("solo", parentId = "solo")))

        assertEquals(listOf("solo"), forest.map { it.work.id })
        assertEquals(1, count(forest))
        // Asked for its own tree, it does not hang under itself either.
        assertEquals(1, count(listOf(WorkTree.of(forest[0].work, forest.map { it.work }))))
    }

    @Test
    fun `the wire's parent, top level and due date are kept`() {
        val wire = Work(
            id = "w_child_1",
            title = "Write the notes",
            state = "blocked",
            topLevelId = "w_top",
            waitsOnMe = true,
            deliverableIds = emptyList(),
            deliverables = emptyList<DeliverableRef>(),
            createdAt = at,
            updatedAt = at,
            parentId = "w_top",
            agentId = "agent-1",
            agentName = "Nova",
            waitKind = "question",
            due = "2026-12-09",
        )

        val work = wire.toDomain()

        assertEquals("w_top", work.parentId)
        assertEquals("w_top", work.topLevelId)
        assertEquals("2026-12-09", work.due)
        assertEquals("question", work.waitKind)
        assertTrue(work.waitsOnMe)
        assertEquals(OpenEnum.Known(WorkStateKind.BLOCKED, "blocked"), work.state)
    }

    @Test
    fun `a task that made itself has no parent, and its top level is itself`() {
        val work = items[0]

        assertNull(work.parentId)
        assertEquals("w_top", work.topLevelId)
        assertNull(work.due)
    }

    private fun count(nodes: List<WorkNode>): Int = nodes.sumOf { 1 + count(it.children) }
}
