package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ConversationNoiseReducer
import com.lumenopen.lumenbox.conversation.LiveTurnDraft
import com.lumenopen.lumenbox.conversation.messageRoleFor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TurnProcessesTest {
    private fun row(id: String, kind: String = "agent") = CommittedMessage(
        id = id, conversationId = "c", kind = kind, role = messageRoleFor(kind),
        createdAt = "", text = "", thinking = id.takeIf { kind == "agent" },
    )

    private fun turns(vararg rows: CommittedMessage): Map<String, TurnProcesses> {
        val messages = rows.toList()
        val draft = LiveTurnDraft("c", "live", thinkingText = "live")
        return processTurns(messages, ConversationNoiseReducer.projectTimeline(messages, draft, true))
    }

    @Test
    fun foldingRemovesOnlyRedundantProcessRows() {
        val messages = listOf(
            row("prompt", "person"), row("header"), row("hidden"), row("reply").copy(text = "Ready"),
            row("file").copy(deliverableIds = listOf("report")), row("question").copy(question = "Publish?"),
        )
        val items = ConversationNoiseReducer.projectTimeline(messages, null, true)
        val turns = processTurns(messages, items)
        val turn = turns.getValue("pill:header")
        val folded = visibleTurnItems(items, turns, turn.toggle(emptyMap(), false))
        assertEquals(items.filterNot { it.stableKey == "msg:hidden" }, folded)
        assertEquals(items, visibleTurnItems(items, turns, turn.toggle(emptyMap(), true)))
    }

    @Test
    fun partialPagesAndUncertainBoundariesDoNotJoin() {
        for (boundary in listOf("teammate", "future", "status", "person", "notice")) {
            val groups = turns(row("a"), row("b"), row("q", "person"), row("c"), row("x", boundary), row("d"))
            assertTrue(groups.isEmpty(), boundary)
        }
        assertTrue(turns(row("q", "person"), row("a"), row("b").copy(conversationId = "other")).isEmpty())
    }

    @Test
    fun newlyArrivingStepsInheritTheTurnChoiceWithoutChangingSingleStepOverrides() {
        val rows = arrayOf(row("q", "person"), row("a"), row("card", "card"), row("b"))
        val first = turns(*rows).getValue("pill:a")
        val expanded = first.toggle(emptyMap(), true) + ("pill:b" to false)
        val groups = turns(*rows, row("c"), row("timer", "notice"), row("d"), row("e"))
        val updated = groups.getValue("pill:c")
        assertEquals(listOf(true, false, true), updated.pills.map { updated.expanded(it, expanded) })
        val next = groups.getValue("pill:d")
        val collapsed = updated.toggle(next.toggle(expanded, true), false)
        assertTrue(next.pills.all { next.expanded(it, collapsed) })
        assertFalse(updated.pills.any { updated.expanded(it, collapsed) })
        assertEquals(5, groups.size)
    }
}
