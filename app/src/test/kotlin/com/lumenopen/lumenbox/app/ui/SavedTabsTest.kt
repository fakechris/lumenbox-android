package com.lumenopen.lumenbox.app.ui

import androidx.compose.runtime.saveable.SaverScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * A tab kept across process death comes back by its name (`INV-2764`): a name this version still
 * has as the tab it names, a name it no longer has as the first screen.
 */
class SavedTabsTest {
    @Test
    fun `a tab this version no longer has comes back as the first screen`() {
        // 需要你 was a tab of its own before it became a segment of 事 (`INV-2760`).
        assertEquals(WorkspacePrimaryDestination.CONVERSATIONS, destinationNamed("NEEDS_YOU"))
        assertEquals(WorkspacePrimaryDestination.CONVERSATIONS, destinationNamed("RUNTIME"))
        assertEquals(WorkspacePrimaryDestination.CONVERSATIONS, destinationNamed("SETTINGS"))
        assertEquals(WorkspacePrimaryDestination.CONVERSATIONS, destinationNamed(null))
    }

    @Test
    fun `a tab this version has comes back as itself`() {
        assertEquals(WorkspacePrimaryDestination.ME, destinationNamed("ME"))
        assertEquals(WorkspacePrimaryDestination.MATTERS, destinationNamed("MATTERS"))
    }

    @Test
    fun `a segment of the matters tab comes back the same way`() {
        assertEquals(MattersSegment.ROUTINES, mattersSegmentNamed("ROUTINES"))
        assertEquals(MattersSegment.BOARD_DELIVERABLES, mattersSegmentNamed("BOARD_DELIVERABLES"))
        // DESKTOP was a segment before 需要你 was (`INV-2760`).
        assertEquals(MattersSegment.BOARD_DELIVERABLES, mattersSegmentNamed("DESKTOP"))
        assertEquals(MattersSegment.BOARD_DELIVERABLES, mattersSegmentNamed(null))
    }

    @Test
    fun `what is saved is the name, and what is read back goes by it`() {
        with(SaverScope { true }) {
            with(destinationSaver) { assertEquals("ME", save(WorkspacePrimaryDestination.ME)) }
            with(mattersSegmentSaver) { assertEquals("ROUTINES", save(MattersSegment.ROUTINES)) }
        }
        assertEquals(WorkspacePrimaryDestination.MATTERS, destinationSaver.restore("MATTERS"))
        assertEquals(WorkspacePrimaryDestination.CONVERSATIONS, destinationSaver.restore("NEEDS_YOU"))
        assertEquals(MattersSegment.NEEDS_YOU, mattersSegmentSaver.restore("NEEDS_YOU"))
        assertEquals(MattersSegment.BOARD_DELIVERABLES, mattersSegmentSaver.restore("DESKTOP"))
    }
}
