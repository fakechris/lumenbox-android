package com.lumenopen.lumenbox.app.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

class ReviewHandoffTest {
    @Test
    fun opensOnlyTheInstalledHttpsOriginAndEscapesTaskId() {
        assertEquals("https://box.example/?task=t%2F1%26task%3Dt2", reviewWebUrl("https://box.example/", "t/1&task=t2"))
        assertNull(reviewWebUrl(null, "t1"))
        assertNull(reviewWebUrl("https://box.example", null))
        assertNull(reviewWebUrl("wss://box.example", "t1"))
        assertNull(reviewWebUrl("https://box.example@other.example/", "t1"))
        assertNull(reviewWebUrl("https://box.example/path", "t1"))
    }

    @Test
    fun quietHoursRetainTheirZoneAndMayCrossMidnight() {
        val zone = ZoneId.of("Asia/Shanghai")
        val start = LocalTime.of(22, 0)
        val end = LocalTime.of(7, 0)
        val preference = quietHoursPreference(start, end, zone)
        assertEquals("22:00", preference?.startLocalTime)
        assertEquals("07:00", preference?.endLocalTime)
        assertEquals(zone.id, preference?.timezone)
        assertNull(quietHoursPreference(start, start, zone))
    }

    @Test
    fun conversationTimeHonorsTheWireOffsetAndOmitsInvalidDates() {
        assertEquals(Instant.parse("2026-12-01T09:00:00Z"), LocalFormats.conversationInstant("2026-12-01T17:00:00+08:00"))
        assertNull(LocalFormats.conversationInstant("2026-12-01"))
        assertNull(LocalFormats.conversationInstant(null))
    }
}
