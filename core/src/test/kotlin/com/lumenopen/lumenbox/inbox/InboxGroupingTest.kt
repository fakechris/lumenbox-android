package com.lumenopen.lumenbox.inbox

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What waits on the person, in the Mac's five groups (`INV-2762`): each of the contract's sixteen
 * kinds in its group, a kind this phone does not know still shown, a notice — only to be read —
 * under 其他需要处理的, and every group in the one order the box and the list share.
 */
class InboxGroupingTest {
    private val sixteen = mapOf(
        "question" to InboxGroup.ANSWER,
        "unanswered" to InboxGroup.ANSWER,
        "approval" to InboxGroup.APPROVE,
        "outbox" to InboxGroup.APPROVE,
        "close-proposal" to InboxGroup.APPROVE,
        "reauthorize" to InboxGroup.APPROVE,
        "review" to InboxGroup.REVIEW,
        "paused" to InboxGroup.STUCK,
        "routine-paused" to InboxGroup.STUCK,
        "exception" to InboxGroup.STUCK,
        "undeliverable" to InboxGroup.STUCK,
        "secret" to InboxGroup.OTHER,
        "nudged" to InboxGroup.OTHER,
        "flagged" to InboxGroup.OTHER,
        "verification" to InboxGroup.OTHER,
        "org-knowledge" to InboxGroup.OTHER,
    )

    @Test
    fun `each of the sixteen kinds waits in the group the Mac puts it in`() {
        assertEquals(16, sixteen.size)
        for ((kind, group) in sixteen) {
            assertEquals(group, InboxGrouping.groupOf(dockItem("item:$kind", kind = kind)), kind)
            assertEquals(kind, InboxKind.of(kind)?.wireName, "known kind: $kind")
        }
    }

    @Test
    fun `the kinds this phone knows by name are exactly the sixteen`() {
        assertEquals(sixteen.keys, InboxKind.entries.map { it.wireName }.toSet())
    }

    @Test
    fun `what the Mac also calls stuck is stuck here`() {
        for (kind in listOf("spend-limit", "provider-resting", "boundary-probe")) {
            assertEquals(InboxGroup.STUCK, InboxGrouping.groupOf(dockItem("item:$kind", kind = kind)), kind)
        }
    }

    @Test
    fun `a kind this phone does not know waits under other things, and is not read as a known one`() {
        assertEquals(InboxGroup.OTHER, InboxGrouping.groupOf(dockItem("item:new", kind = "something-new")))
        assertNull(InboxKind.of("something-new"))
        assertNull(InboxKind.of(""))
    }

    @Test
    fun `a notice only to be read waits under other things whatever its kind`() {
        val notice = dockItem("approval:ap_1", kind = "approval", actions = listOf("allow", "deny"), decision = false)

        assertEquals(InboxGroup.OTHER, InboxGrouping.groupOf(notice))
        assertTrue(InboxActions.isReadOnly(notice))
    }

    @Test
    fun `the groups come in the Mac's order, each in the order the box and the list share`() {
        val items = listOf(
            dockItem("stuck-late", kind = "exception", deadline = "2026-12-08T12:00:00Z"),
            dockItem("other-1", kind = "flagged"),
            dockItem("stuck-soon", kind = "paused", deadline = "2026-12-08T08:00:00Z"),
            dockItem("stuck-no-clock", kind = "undeliverable"),
            dockItem("approve-1", kind = "approval"),
            dockItem("approve-late", kind = "outbox", deadline = "2026-12-09T12:00:00Z"),
            dockItem("answer-1", kind = "question"),
            dockItem("review-1", kind = "review"),
        )

        val grouped = InboxGrouping.grouped(items)

        assertEquals(
            listOf(InboxGroup.ANSWER, InboxGroup.APPROVE, InboxGroup.REVIEW, InboxGroup.STUCK, InboxGroup.OTHER),
            grouped.map { it.group },
        )
        assertEquals(listOf("approve-late", "approve-1"), grouped.first { it.group == InboxGroup.APPROVE }.items.map { it.id })
        assertEquals(listOf("stuck-soon", "stuck-late", "stuck-no-clock"), grouped.first { it.group == InboxGroup.STUCK }.items.map { it.id })
        // Nothing is lost on the way into the groups.
        assertEquals(items.size, grouped.sumOf { it.items.size })
    }

    @Test
    fun `a group with nothing in it is not shown`() {
        assertEquals(listOf(InboxGroup.ANSWER), InboxGrouping.grouped(listOf(dockItem("only", kind = "question"))).map { it.group })
        assertTrue(InboxGrouping.grouped(emptyList()).isEmpty())
    }
}
