package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.push.QuietHoursPreference
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Whether the clock stands inside the quiet hours now (`INV-2763`). The preference keeps
 * `HH:mm` times in the timezone it names; a window whose end is before its start runs over
 * midnight. The start minute is inside, the end minute is out again; a preference that cannot be
 * read — no timezone, no readable time, or a window of no length — is no quiet hours at all.
 */
object MeQuietHours {

    /** Whether [at] stands inside [preference]'s window, read in the window's own timezone. */
    fun inQuietHoursNow(preference: QuietHoursPreference?, at: ZonedDateTime): Boolean {
        val pref = preference ?: return false
        val zone = runCatching { ZoneId.of(pref.timezone) }.getOrNull() ?: return false
        val start = parseTime(pref.startLocalTime) ?: return false
        val end = parseTime(pref.endLocalTime) ?: return false
        if (start == end) return false
        val now = at.withZoneSameInstant(zone).toLocalTime()
        return if (start < end) {
            !now.isBefore(start) && now.isBefore(end)
        } else {
            // The window runs over midnight: from the start minute to the day's end, and from the
            // day's beginning to the end minute.
            !now.isBefore(start) || now.isBefore(end)
        }
    }

    /** Whether the clock stands inside the window now. */
    fun inQuietHoursNow(preference: QuietHoursPreference?): Boolean =
        inQuietHoursNow(preference, ZonedDateTime.now())

    private fun parseTime(raw: String): LocalTime? =
        runCatching { LocalTime.parse(raw.trim()) }.getOrNull()
}
