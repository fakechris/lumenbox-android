package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.app.R
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RosterReadTest {
    @Test
    fun `only a complete Mac read suggests creating an agent`() {
        assertEquals(R.string.roster_empty_installation, RosterRead.COMPLETE.emptyMessage(personal = true))
        assertEquals(R.string.roster_empty_org, RosterRead.COMPLETE.emptyMessage(personal = false))
        assertEquals(R.string.roster_offline_mac, RosterRead.OFFLINE.emptyMessage(personal = true))
        assertEquals(R.string.roster_offline_org, RosterRead.OFFLINE.emptyMessage(personal = false))
        for (personal in listOf(true, false)) {
            assertEquals(R.string.roster_loading, RosterRead.LOADING.emptyMessage(personal))
            assertEquals(R.string.roster_load_failed, RosterRead.FAILED.emptyMessage(personal))
        }
    }
}
