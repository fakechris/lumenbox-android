package com.lumenopen.lumenbox.me

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** When the app lock covers the app (`INV-2763`), and how the text size stands beside the system's. */
class AppLockPolicyTest {
    private val open = AppLockSnapshot.OPEN
    private val covered = AppLockSnapshot(covered = true, waiting = true)

    @Test
    fun `with the lock on, the app is covered from the moment it is opened`() {
        assertEquals(covered, AppLockPolicy.on(AppLockEvent.OPENED, open, lockEnabled = true))
    }

    @Test
    fun `with the lock off, nothing is ever covered`() {
        for (event in AppLockEvent.entries) {
            assertEquals(open, AppLockPolicy.on(event, open, lockEnabled = false), event.name)
            assertEquals(open, AppLockPolicy.on(event, covered, lockEnabled = false), event.name)
        }
    }

    @Test
    fun `going to the background covers it, and coming back asks once`() {
        val inBackground = AppLockPolicy.on(AppLockEvent.WENT_TO_BACKGROUND, open, lockEnabled = true)
        assertEquals(AppLockSnapshot(covered = true, waiting = false), inBackground)

        val back = AppLockPolicy.on(AppLockEvent.CAME_BACK, inBackground, lockEnabled = true)
        assertEquals(AppLockSnapshot(covered = true, waiting = true), back)
        // Coming back again while it is already waiting asks nothing more.
        assertEquals(back, AppLockPolicy.on(AppLockEvent.CAME_BACK, back, lockEnabled = true))
        // It stays covered until the person unlocks it.
        assertEquals(AppLockSnapshot(covered = true, waiting = false), AppLockPolicy.on(AppLockEvent.WENT_TO_BACKGROUND, back, lockEnabled = true))
    }

    @Test
    fun `unlocked is open, until the app goes to the background again`() {
        val unlocked = AppLockPolicy.on(AppLockEvent.UNLOCKED, covered, lockEnabled = true)

        assertEquals(open, unlocked)
        assertEquals(AppLockSnapshot(covered = true, waiting = false), AppLockPolicy.on(AppLockEvent.WENT_TO_BACKGROUND, unlocked, lockEnabled = true))
    }

    @Test
    fun `coming back when nothing covers it asks nothing`() {
        val back = AppLockPolicy.on(AppLockEvent.CAME_BACK, open, lockEnabled = true)

        assertFalse(back.covered)
        assertFalse(back.waiting)
    }

    @Test
    fun `the app's text size multiplies the system's and never replaces it`() {
        assertEquals(1.3f, TextSize.STANDARD.fontScale(1.3f), 0.0001f)
        assertEquals(1.3f * 1.15f, TextSize.LARGE.fontScale(1.3f), 0.0001f)
        assertEquals(0.85f * 1.3f, TextSize.EXTRA_LARGE.fontScale(0.85f), 0.0001f)
        assertTrue(TextSize.LARGE.fontScale(1.0f) > TextSize.STANDARD.fontScale(1.0f))
        assertTrue(TextSize.EXTRA_LARGE.fontScale(1.0f) > TextSize.LARGE.fontScale(1.0f))
    }
}
