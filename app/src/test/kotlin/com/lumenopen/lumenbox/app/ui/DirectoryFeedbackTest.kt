package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.conversation.UndeliveredConversation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DirectoryFeedbackTest {
    @Test
    fun `only the delivered draft loses its failure even when another draft has identical text`() {
        val delivered = UndeliveredConversation("a", "Hello")
        val pending = delivered.copy(key = "b")
        val failure = DirectoryFeedback("failed", delivered.key)
        assertEquals("failed", failure.visibleMessage(listOf(delivered, pending)))
        assertNull(failure.visibleMessage(listOf(pending)))
        assertNull(failure.visibleMessage(emptyList()))
        assertEquals("failed", failure.copy(draftKey = pending.key).visibleMessage(listOf(pending)))
        assertEquals("other", DirectoryFeedback("other").visibleMessage(emptyList()))
    }
}
