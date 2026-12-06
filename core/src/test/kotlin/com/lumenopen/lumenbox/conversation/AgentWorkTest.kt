package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.OpenEnum
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What else a conversation stands on (INV-2761): the bar of the agent's unfinished work, the
 * deliverable a file it sent is, and the tasks its words name.
 */
class AgentWorkTest {
    private fun state(kind: WorkStateKind) = OpenEnum.Known(kind, kind.wireName)

    @Test
    fun `only the two states a piece of work ends in are finished`() {
        assertTrue(AgentWork.isFinished(state(WorkStateKind.DONE)))
        assertTrue(AgentWork.isFinished(state(WorkStateKind.DROPPED)))
        assertFalse(AgentWork.isFinished(state(WorkStateKind.OPEN)))
        assertFalse(AgentWork.isFinished(state(WorkStateKind.DOING)))
        assertFalse(AgentWork.isFinished(state(WorkStateKind.BLOCKED)))
        assertFalse(AgentWork.isFinished(state(WorkStateKind.REVIEW)))
    }

    @Test
    fun `a state this client was not built with is not one it knows a piece of work ends in`() {
        assertFalse(AgentWork.isFinished(unknownState()))
    }

    @Test
    fun `what is unfinished keeps the order the server gave it`() {
        val work = listOf(
            workItem(id = "wrk_1", state = state(WorkStateKind.DOING)),
            workItem(id = "wrk_2", state = state(WorkStateKind.DONE)),
            workItem(id = "wrk_3", state = state(WorkStateKind.REVIEW)),
            workItem(id = "wrk_4", state = unknownState()),
            workItem(id = "wrk_5", state = state(WorkStateKind.DROPPED)),
        )

        assertEquals(listOf("wrk_1", "wrk_3", "wrk_4"), AgentWork.unfinished(work).map { it.id })
    }

    @Test
    fun `the bar counts what is unfinished and what of that waits on the person`() {
        val work = listOf(
            workItem(id = "wrk_1", state = state(WorkStateKind.DOING)),
            workItem(id = "wrk_2", state = state(WorkStateKind.BLOCKED), waitsOnMe = true),
            workItem(id = "wrk_3", state = state(WorkStateKind.REVIEW), waitsOnMe = true),
            workItem(id = "wrk_4", state = state(WorkStateKind.DONE), waitsOnMe = true),
        )

        val summary = AgentWork.summary(work)
        assertEquals(3, summary.underway)
        assertEquals(2, summary.waiting)
        assertFalse(summary.isQuiet)
    }

    @Test
    fun `nothing unfinished is a quiet bar`() {
        val summary = AgentWork.summary(listOf(workItem(id = "wrk_1", state = state(WorkStateKind.DONE))))

        assertEquals(0, summary.underway)
        assertTrue(summary.isQuiet)
    }

    @Test
    fun `a file is matched by the last part of its name, wherever it was put`() {
        val work = listOf(
            workItem(
                id = "wrk_1",
                conversationId = "conv-a",
                deliverables = listOf(deliverable(id = "dlv_1", title = "out/q3-summary.md")),
            ),
        )

        assertEquals("dlv_1", AgentWork.handedOver("reports/q3-summary.md", work, "conv-a")?.id)
    }

    @Test
    fun `this conversation's own deliverable wins over another conversation's newer one`() {
        val work = listOf(
            workItem(
                id = "wrk_elsewhere",
                conversationId = "conv-b",
                deliverables = listOf(deliverable(id = "dlv_newer", title = "q3-summary.md", createdAt = "2026-11-29T09:00:00Z")),
            ),
            workItem(
                id = "wrk_here",
                conversationId = "conv-a",
                deliverables = listOf(deliverable(id = "dlv_here", title = "q3-summary.md", createdAt = "2026-11-28T09:00:00Z")),
            ),
        )

        assertEquals("dlv_here", AgentWork.handedOver("q3-summary.md", work, "conv-a")?.id)
    }

    @Test
    fun `among equals the newest deliverable wins`() {
        val work = listOf(
            workItem(
                id = "wrk_1",
                conversationId = "conv-a",
                deliverables = listOf(deliverable(id = "dlv_old", title = "q3-summary.md", createdAt = "2026-11-28T09:00:00Z")),
            ),
            workItem(
                id = "wrk_2",
                conversationId = "conv-a",
                deliverables = listOf(deliverable(id = "dlv_new", title = "q3-summary.md", createdAt = "2026-11-29T09:00:00Z")),
            ),
        )

        assertEquals("dlv_new", AgentWork.handedOver("q3-summary.md", work, "conv-a")?.id)
    }

    @Test
    fun `a file nothing handed over under that name cannot be opened from here`() {
        val work = listOf(
            workItem(
                id = "wrk_1",
                conversationId = "conv-a",
                deliverables = listOf(deliverable(id = "dlv_1", title = "q3-summary.md")),
            ),
        )

        assertNull(AgentWork.handedOver("notes.txt", work, "conv-a"))
        assertNull(AgentWork.handedOver("", work, "conv-a"))
        assertNull(AgentWork.handedOver("q3-summary.md", emptyList(), "conv-a"))
    }

    @Test
    fun `a task is named only as a whole word`() {
        val work = listOf(workItem(id = "wrk_1"), workItem(id = "t1"), workItem(id = "t12"))

        assertEquals(listOf("wrk_1"), AgentWork.mentions("see wrk_1 please", work).map { it.work.id })
        assertEquals(listOf("t12"), AgentWork.mentions("t12", work).map { it.work.id })
        assertTrue(AgentWork.mentions("wrk_1x", work).isEmpty())
        assertTrue(AgentWork.mentions("xwrk_1", work).isEmpty())
    }

    @Test
    fun `an id that reads like a word of the language is not looked for`() {
        val work = listOf(workItem(id = "build"), workItem(id = "wrk_2"))

        assertTrue(AgentWork.mentions("build the thing", work).isEmpty())
        assertEquals(listOf("wrk_2"), AgentWork.mentions("build wrk_2", work).map { it.work.id })
        assertTrue(AgentWork.readsAsAWord("build"))
        assertFalse(AgentWork.readsAsAWord("wrk_2"))
        assertFalse(AgentWork.readsAsAWord("abcdefgh"))
    }

    @Test
    fun `the tasks named are in the order they stand, with where they stand`() {
        val work = listOf(workItem(id = "wrk_1"), workItem(id = "wrk_2"))
        val text = "wrk_2 then wrk_1"

        val mentions = AgentWork.mentions(text, work)

        assertEquals(listOf("wrk_2", "wrk_1"), mentions.map { it.work.id })
        assertEquals(0, mentions[0].start)
        assertEquals(5, mentions[0].endExclusive)
        assertEquals(11, mentions[1].start)
        assertEquals(16, mentions[1].endExclusive)
        assertTrue(mentions.none { it.start >= it.endExclusive })
    }

    @Test
    fun `nothing is named in nothing`() {
        val work = listOf(workItem(id = "wrk_1"))

        assertTrue(AgentWork.mentions("", work).isEmpty())
        assertTrue(AgentWork.mentions("wrk_1", emptyList()).isEmpty())
    }
}
