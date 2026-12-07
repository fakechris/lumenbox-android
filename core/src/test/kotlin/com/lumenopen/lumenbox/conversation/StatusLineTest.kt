package com.lumenopen.lumenbox.conversation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The status line of a conversation list: only what is true right now is written. */
class StatusLineTest {
    @Test
    fun `a part that is not there leaves no trace`() {
        assertEquals("a · c", statusLine("a", null, "c"))
        assertEquals("a", statusLine("a", null))
        assertEquals("", statusLine(null, null))
    }

    @Test
    fun `what is there is joined with a middle dot`() {
        assertEquals("synced · offline · 2 to sync", statusLine("synced", "offline", "2 to sync"))
        assertEquals("synced", statusLine("synced"))
    }
}
