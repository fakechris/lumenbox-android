package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.push.QuietHoursPreference
import java.time.ZonedDateTime
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The quiet hours' arithmetic (`INV-2763`): the start minute is inside, the end minute is out
 * again, a window that runs over midnight holds the small hours, and a preference that cannot be
 * read is no quiet hours at all. A pure function, so the boundary minutes are said here exactly.
 */
class MeQuietHoursTest {
    private fun at(hour: Int, minute: Int): ZonedDateTime =
        ZonedDateTime.parse("2026-03-08T%02d:%02d:00+08:00[Asia/Shanghai]".format(hour, minute))

    @Test
    fun `a window inside one day holds its minutes and lets the rest go`() {
        val preference = QuietHoursPreference("09:00", "18:00", "Asia/Shanghai")
        assertFalse(MeQuietHours.inQuietHoursNow(preference, at(8, 59)))
        assertTrue(MeQuietHours.inQuietHoursNow(preference, at(9, 0)))
        assertTrue(MeQuietHours.inQuietHoursNow(preference, at(12, 0)))
        assertTrue(MeQuietHours.inQuietHoursNow(preference, at(17, 59)))
        assertFalse(MeQuietHours.inQuietHoursNow(preference, at(18, 0)))
        assertFalse(MeQuietHours.inQuietHoursNow(preference, at(23, 30)))
    }

    @Test
    fun `a window over midnight holds the small hours`() {
        val preference = QuietHoursPreference("22:00", "07:00", "Asia/Shanghai")
        assertFalse(MeQuietHours.inQuietHoursNow(preference, at(21, 59)))
        assertTrue(MeQuietHours.inQuietHoursNow(preference, at(22, 0)))
        assertTrue(MeQuietHours.inQuietHoursNow(preference, at(23, 30)))
        assertTrue(MeQuietHours.inQuietHoursNow(preference, at(3, 0)))
        assertTrue(MeQuietHours.inQuietHoursNow(preference, at(6, 59)))
        assertFalse(MeQuietHours.inQuietHoursNow(preference, at(7, 0)))
        assertFalse(MeQuietHours.inQuietHoursNow(preference, at(12, 0)))
    }

    @Test
    fun `the window is read in its own timezone, not the caller's`() {
        // Read in UTC, the window 22:00–07:00 is 06:00–15:00 in Shanghai (+8). So 07:00 Shanghai is
        // 23:00 the evening before in UTC — inside — and 15:01 Shanghai is 07:01 UTC — out again.
        val preference = QuietHoursPreference("22:00", "07:00", "UTC")
        assertFalse(MeQuietHours.inQuietHoursNow(preference, at(5, 59)))
        assertTrue(MeQuietHours.inQuietHoursNow(preference, at(7, 0)))
        assertFalse(MeQuietHours.inQuietHoursNow(preference, at(15, 1)))
    }

    @Test
    fun `a preference that cannot be read is no quiet hours at all`() {
        assertFalse(MeQuietHours.inQuietHoursNow(null, at(12, 0)))
        assertFalse(MeQuietHours.inQuietHoursNow(QuietHoursPreference("09:00", "18:00", "Not/AZone"), at(12, 0)))
        assertFalse(MeQuietHours.inQuietHoursNow(QuietHoursPreference("nine", "18:00", "UTC"), at(12, 0)))
        assertFalse(MeQuietHours.inQuietHoursNow(QuietHoursPreference("09:00", "18:00", "UTC"), at(12, 0)))
        // A window of no length is no window.
        assertFalse(MeQuietHours.inQuietHoursNow(QuietHoursPreference("09:00", "09:00", "UTC"), at(9, 0)))
    }
}
