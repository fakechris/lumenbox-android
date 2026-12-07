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
        assertEquals(WorkspacePrimaryDestination.CONVERSATIONS, destinationNamed("RUNTIME"))
        assertEquals(WorkspacePrimaryDestination.CONVERSATIONS, destinationNamed("SETTINGS"))
        assertEquals(WorkspacePrimaryDestination.CONVERSATIONS, destinationNamed(null))
    }

    @Test
    fun `a tab this version has comes back as itself`() {
        assertEquals(WorkspacePrimaryDestination.ME, destinationNamed("ME"))
        assertEquals(WorkspacePrimaryDestination.NEEDS_YOU, destinationNamed("NEEDS_YOU"))
    }

    @Test
    fun `a segment of the matters tab comes back the same way`() {
        assertEquals(RuntimeSubMode.ROUTINES, runtimeSubModeNamed("ROUTINES"))
        assertEquals(RuntimeSubMode.DESKTOP, runtimeSubModeNamed("BOARD"))
        assertEquals(RuntimeSubMode.DESKTOP, runtimeSubModeNamed(null))
    }

    @Test
    fun `what is saved is the name, and what is read back goes by it`() {
        with(SaverScope { true }) {
            with(destinationSaver) { assertEquals("ME", save(WorkspacePrimaryDestination.ME)) }
            with(runtimeSubModeSaver) { assertEquals("ROUTINES", save(RuntimeSubMode.ROUTINES)) }
        }
        assertEquals(WorkspacePrimaryDestination.MATTERS, destinationSaver.restore("MATTERS"))
        assertEquals(WorkspacePrimaryDestination.CONVERSATIONS, destinationSaver.restore("RUNTIME"))
        assertEquals(RuntimeSubMode.BOARD_DELIVERABLES, runtimeSubModeSaver.restore("BOARD_DELIVERABLES"))
    }
}
