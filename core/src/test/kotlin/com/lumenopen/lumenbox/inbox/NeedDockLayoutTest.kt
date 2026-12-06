package com.lumenopen.lumenbox.inbox

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The height rules of the conversation page (INV-2761): the keyboard has the room first; with it
 * down an open card takes the composer's lines and a share of the height on show; scrolling the
 * stream changes nothing, because the dock is pinned above the composer.
 */
class NeedDockLayoutTest {
    @Test
    fun `with the keyboard up the dock is one line and the bar is put away`() {
        val layout = NeedDockLayout.resolve(waiting = 2, opened = false, keyboardUp = true)

        assertEquals(NeedDockLayout.Height.LINE, layout.dock)
        assertFalse(layout.topBarShown)
        assertFalse(layout.composerOneLine)
    }

    @Test
    fun `with the keyboard up and nothing waiting there is no dock and no bar`() {
        val layout = NeedDockLayout.resolve(waiting = 0, opened = true, keyboardUp = true)

        assertEquals(NeedDockLayout.Height.NONE, layout.dock)
        assertFalse(layout.topBarShown)
    }

    @Test
    fun `with nothing waiting there is no dock, and the bar is shown`() {
        val layout = NeedDockLayout.resolve(waiting = 0, opened = false, keyboardUp = false)

        assertEquals(NeedDockLayout.Height.NONE, layout.dock)
        assertTrue(layout.topBarShown)
        assertFalse(layout.composerOneLine)
    }

    @Test
    fun `something waiting stands folded, two lines, and the composer keeps its lines`() {
        val layout = NeedDockLayout.resolve(waiting = 1, opened = false, keyboardUp = false)

        assertEquals(NeedDockLayout.Height.FOLDED, layout.dock)
        assertTrue(layout.topBarShown)
        assertFalse(layout.composerOneLine)
    }

    @Test
    fun `an opened card takes the composer's lines`() {
        val layout = NeedDockLayout.resolve(waiting = 1, opened = true, keyboardUp = false)

        assertEquals(NeedDockLayout.Height.OPEN, layout.dock)
        assertTrue(layout.topBarShown)
        assertTrue(layout.composerOneLine)
    }

    @Test
    fun `the keyboard puts an opened card away without undoing it`() {
        // The person opened it; with the keyboard up it is a line, and what was opened is still
        // `opened = true` on the caller's side, so it comes back when the keyboard goes down.
        val up = NeedDockLayout.resolve(waiting = 1, opened = true, keyboardUp = true)
        val down = NeedDockLayout.resolve(waiting = 1, opened = true, keyboardUp = false)

        assertEquals(NeedDockLayout.Height.LINE, up.dock)
        assertEquals(NeedDockLayout.Height.OPEN, down.dock)
    }

    @Test
    fun `a card being typed into stays open while the keyboard is up`() {
        // Putting the card away would take the text being typed with it.
        val layout = NeedDockLayout.resolve(
            waiting = 1,
            opened = true,
            keyboardUp = true,
            typingInDock = true,
        )

        assertEquals(NeedDockLayout.Height.OPEN, layout.dock)
        assertFalse(layout.topBarShown)
        assertTrue(layout.composerOneLine)
    }

    @Test
    fun `the keyboard for the composer still puts the card away`() {
        // Not opened, nothing waiting, or the keyboard is not the card's own field's.
        assertEquals(
            NeedDockLayout.Height.LINE,
            NeedDockLayout.resolve(waiting = 1, opened = false, keyboardUp = true, typingInDock = true).dock,
        )
        assertEquals(
            NeedDockLayout.Height.NONE,
            NeedDockLayout.resolve(waiting = 0, opened = true, keyboardUp = true, typingInDock = true).dock,
        )
        assertEquals(
            NeedDockLayout.Height.LINE,
            NeedDockLayout.resolve(waiting = 1, opened = true, keyboardUp = true, typingInDock = false).dock,
        )
    }

    @Test
    fun `scrolling the stream changes nothing`() {
        for (waiting in 0..2) {
            for (opened in listOf(false, true)) {
                for (keyboardUp in listOf(false, true)) {
                    assertEquals(
                        NeedDockLayout.resolve(waiting, opened, keyboardUp, scrolling = false),
                        NeedDockLayout.resolve(waiting, opened, keyboardUp, scrolling = true),
                    )
                }
            }
        }
    }

    @Test
    fun `an opened card takes at most its share of the height on show`() {
        assertEquals(383, NeedDockLayout.openAtMost(852))
        assertEquals(0, NeedDockLayout.openAtMost(1))
        assertEquals(44, NeedDockLayout.LINE_AT_MOST_DP)
        assertEquals(72, NeedDockLayout.FOLDED_AT_MOST_DP)
    }
}
