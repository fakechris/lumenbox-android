package com.lumenopen.lumenbox.roster

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** The open conversation (INV-2760): what moves it, and — written down as well — what does not. */
class ConversationSelectionTest {
    @Test
    fun `opening a conversation says which, whose, and how`() {
        assertEquals(
            ConversationSelection("c1", "a1", origin = ConversationSelection.Origin.ROSTER),
            ConversationSelectionRules.opened("c1", "a1", ConversationSelection.Origin.ROSTER),
        )
        assertEquals(
            ConversationSelection("c1", "a1", inboxId = "q1", origin = ConversationSelection.Origin.INBOX),
            ConversationSelectionRules.opened("c1", "a1", ConversationSelection.Origin.INBOX, inboxId = "q1"),
        )
    }

    @Test
    fun `one opened from the board is the open one, wherever the person was before`() {
        val opened = ConversationSelectionRules.openedFromBoard("c9", "a9")

        assertEquals(ConversationSelection("c9", "a9", origin = ConversationSelection.Origin.BOARD), opened)
        assertNull(opened.inboxId)
    }

    @Test
    fun `when the list changes the open one stays, and is cleared when it is gone`() {
        val open = ConversationSelectionRules.opened("c1", "a1", ConversationSelection.Origin.ROSTER)

        assertSame(open, ConversationSelectionRules.afterConversationsChanged(open, setOf("c1", "c2")))
        assertNull(ConversationSelectionRules.afterConversationsChanged(open, setOf("c2")))
        assertNull(ConversationSelectionRules.afterConversationsChanged(null, setOf("c1")))
    }

    @Test
    fun `something changing in another conversation does not move the open one`() {
        val open = ConversationSelectionRules.opened("c1", "a1", ConversationSelection.Origin.ROSTER)

        assertSame(open, ConversationSelectionRules.afterSomethingChanged(open))
        assertNull(ConversationSelectionRules.afterSomethingChanged(null))
    }

    @Test
    fun `tapping a row opens the agent's main conversation, and a row without one answers nothing`() {
        val withMain = RosterRow("a1", "A", null, emptyList(), false, AgentAttention.IDLE, 0, null, null, "c-main")
        val withoutMain = withMain.copy(agentId = "a2", mainConversationId = null)
        val open = ConversationSelectionRules.opened("c-other", "a9", ConversationSelection.Origin.LIST)

        assertEquals(
            ConversationSelection("c-main", "a1", origin = ConversationSelection.Origin.ROSTER),
            ConversationSelectionRules.afterAgentTapped(withMain, open),
        )
        // Another conversation being open does not turn a tap on this agent into reopening that one.
        assertNull(ConversationSelectionRules.afterAgentTapped(withoutMain, open))
        assertNull(ConversationSelectionRules.afterAgentTapped(withoutMain, null))
    }

    @Test
    fun `a conversation is gone only from a list read to its end`() {
        val open = ConversationSelectionRules.opened("c1", "a1", ConversationSelection.Origin.ROSTER)

        // The whole list was read, and it is not in it.
        assertNull(ConversationSelectionRules.afterConversationsRead(open, setOf("c2"), complete = true))
        assertSame(open, ConversationSelectionRules.afterConversationsRead(open, setOf("c1", "c2"), complete = true))
        // The newest page of a long list, or what is cached: the conversation may be beyond it.
        assertSame(open, ConversationSelectionRules.afterConversationsRead(open, setOf("c2"), complete = false))
        assertNull(ConversationSelectionRules.afterConversationsRead(null, setOf("c2"), complete = true))
    }
}
