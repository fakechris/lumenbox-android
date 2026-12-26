package com.lumenopen.lumenbox.app.ui

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * A time and a size the way this phone writes them (`INV-2764`): in the app's language, by the system's
 * conventions for dates and for units. Nothing here names a locale or a pattern — the system's choice is the
 * product's. `LocalizedFormatsTest` keeps the rest of the app from naming one either.
 */
object LocalFormats {
    internal fun conversationInstant(at: String?): Instant? =
        at?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }

    fun chatTime(context: Context, instant: Instant): String {
        val millis = instant.toEpochMilli()
        return if (DateUtils.isToday(millis)) DateUtils.formatDateTime(context, millis, DateUtils.FORMAT_SHOW_TIME)
        else moment(context, instant)
    }

    fun conversationMoment(context: Context, at: String?): String? =
        conversationInstant(at)?.let {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(context.resources.configuration.locales[0])
                .withZone(ZoneId.systemDefault())
                .format(it)
        }

    /**
     * A moment as the person writes it — `2001年1月14日 20:30`, `Jan 14, 2001, 8:30 PM` — in the phone's time
     * zone, with the month short enough for one line of a card.
     */
    fun moment(context: Context, instant: Instant): String = DateUtils.formatDateTime(
        context,
        instant.toEpochMilli(),
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )

    /**
     * A number of bytes as the system names it in its own settings — `1.5 MB`, `820 kB`, `7 B`: counted the way
     * the system counts, by thousands.
     */
    fun byteSize(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

    /**
     * A moment relative to now — `3 minutes ago`, `3 分钟前` — as the system writes it, from the
     * server's own timestamp of a conversation (`INV-2760`). A time that cannot be read is no
     * time: nothing is said where one would stand.
     */
    fun relative(context: Context, at: String?): String? {
        if (at.isNullOrBlank()) return null
        val instant = runCatching { OffsetDateTime.parse(at).toInstant() }.getOrNull()
            ?: runCatching { Instant.parse(at) }.getOrNull()
            ?: return null
        return DateUtils.getRelativeTimeSpanString(
            instant.toEpochMilli(),
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
        ).toString()
    }
}
