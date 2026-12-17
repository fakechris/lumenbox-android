package com.lumenopen.lumenbox.inbox

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A row of 「需要你」 (`INV-2762`): its buttons are its item's `actions` and nothing by kind — none
 * offered, and it is read-only — and where it opens: its conversation, the task's detail, or in place.
 */
class InboxRowTest {
    @Test
    fun `the buttons are what the item offers, in the order it offers them`() {
        val item = dockItem("close-proposal:cp_1", kind = "close-proposal", actions = listOf("put-off", "done", "keep-open"))

        assertEquals(
            listOf(InboxAction.PUT_OFF, InboxAction.DONE, InboxAction.KEEP_OPEN),
            InboxActions.offered(item),
        )
    }

    @Test
    fun `no button is chosen by kind`() {
        // An approval that offers only a way out has only a way out, whatever an approval usually offers.
        assertEquals(listOf(InboxAction.DENY), InboxActions.offered(dockItem("approval:ap_1", kind = "approval", actions = listOf("deny"))))
        // A question with nothing to press is read only, though a question usually takes an answer.
        assertTrue(InboxActions.isReadOnly(dockItem("question:q_1", kind = "question", actions = emptyList())))
    }

    @Test
    fun `an action this phone does not know is not a button, and one offered twice is one button`() {
        val item = dockItem("outbox:dr_1", kind = "outbox", actions = listOf("approve", "approve", "send-later", "open-on-page"))

        assertEquals(listOf(InboxAction.APPROVE), InboxActions.offered(item))
        assertFalse(InboxActions.isReadOnly(item))
    }

    @Test
    fun `nothing offered is read-only`() {
        val item = dockItem("org-knowledge:ok_1", kind = "org-knowledge", actions = emptyList())

        assertEquals(emptyList<InboxAction>(), InboxActions.offered(item))
        assertTrue(InboxActions.isReadOnly(item))
    }

    @Test
    fun `review offers no mobile decision and opens a read-only task when available`() {
        val review = dockItem("review:1", kind = "review", workId = "t1", actions = listOf("done", "put-off"))
        assertTrue(InboxActions.isReadOnly(review))
        assertEquals(InboxLanding.TaskDetail("review:1", "t1", readOnly = true), InboxLanding.of(review))
        assertEquals(InboxLanding.InPlace("review:2"), InboxLanding.of(dockItem("review:2", kind = "review")))
    }

    @Test
    fun `a thing in a conversation opens that conversation with its card up`() {
        val landing = InboxLanding.of(dockItem("question:q_1", kind = "question", conversationId = "conv-9", workId = "wrk_1"))

        assertEquals(InboxLanding.Conversation("question:q_1", "conv-9"), landing)
    }

    @Test
    fun `a thing with an agent and in no conversation opens the agent's main one`() {
        val item = dockItem("question:q_2", kind = "question", agentId = "agent-4", workId = "wrk_1")

        assertEquals(
            InboxLanding.Conversation("question:q_2", "conv-main"),
            InboxLanding.of(item, mainConversationOf = { if (it == "agent-4") "conv-main" else null }),
        )
        // This phone knows of no conversation of that agent: the task is what is left.
        assertEquals(
            InboxLanding.TaskDetail("question:q_2", "wrk_1"),
            InboxLanding.of(item, mainConversationOf = { null }),
        )
    }

    @Test
    fun `a thing only about work opens the task's detail`() {
        assertEquals(
            InboxLanding.TaskDetail("close-proposal:cp_1", "wrk_7"),
            InboxLanding.of(dockItem("close-proposal:cp_1", kind = "close-proposal", workId = "wrk_7")),
        )
    }

    @Test
    fun `a thing with neither is answered where it stands`() {
        assertEquals(InboxLanding.InPlace("org-knowledge:ok_1"), InboxLanding.of(dockItem("org-knowledge:ok_1", kind = "org-knowledge")))
    }

    @Test
    fun `blank ids are as good as none`() {
        val item = dockItem("x:1", kind = "verification", conversationId = "  ", agentId = " ", workId = " ")

        assertEquals(InboxLanding.InPlace("x:1"), InboxLanding.of(item, mainConversationOf = { "conv-main" }))
    }
}
