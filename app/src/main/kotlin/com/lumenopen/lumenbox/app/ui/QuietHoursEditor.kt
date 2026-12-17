package com.lumenopen.lumenbox.app.ui

import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.push.QuietHoursPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal fun quietHoursPreference(start: LocalTime, end: LocalTime, zone: ZoneId): QuietHoursPreference? =
    if (start == end) null else QuietHoursPreference(start.toString(), end.toString(), zone.id)

private data class QuietHoursEdit(val preference: QuietHoursPreference?, val retry: Boolean = false)

@Composable
internal fun QuietHoursEditor(
    connectionId: String,
    initial: QuietHoursPreference?,
    save: suspend (QuietHoursPreference?) -> Boolean,
) {
    val context = LocalContext.current
    val latestSave by rememberUpdatedState(save)
    var enabled by remember(connectionId) { mutableStateOf(initial != null) }
    var start by remember(connectionId) { mutableStateOf(parseQuietTime(initial?.startLocalTime, LocalTime.of(22, 0))) }
    var end by remember(connectionId) { mutableStateOf(parseQuietTime(initial?.endLocalTime, LocalTime.of(7, 0))) }
    val zone = remember(connectionId) {
        initial?.timezone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
    }
    var pending by remember(connectionId) { mutableStateOf<QuietHoursEdit?>(null) }
    var failed by remember(connectionId) { mutableStateOf(false) }
    var saved by remember(connectionId) { mutableStateOf(false) }

    fun edited() {
        failed = false
        saved = false
        val value = if (enabled) quietHoursPreference(start, end, zone) else null
        pending = if (enabled && value == null) null else QuietHoursEdit(value)
    }

    LaunchedEffect(connectionId, pending) {
        val edit = pending ?: return@LaunchedEffect
        if (!edit.retry) delay(500)
        val ok = try {
            latestSave(edit.preference)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        failed = !ok
        saved = ok
        pending = null
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.push_quiet_hours), modifier = Modifier.weight(1f))
        Switch(
            checked = enabled,
            onCheckedChange = { enabled = it; edited() },
            modifier = Modifier.testTag("quiet-hours-switch"),
        )
    }
    if (enabled) {
        val format = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
            .withLocale(context.resources.configuration.locales[0])
        for (isStart in listOf(true, false)) {
            val time = if (isStart) start else end
            OutlinedButton(onClick = {
                TimePickerDialog(
                    context,
                    { _, hour, minute ->
                        if (isStart) start = LocalTime.of(hour, minute) else end = LocalTime.of(hour, minute)
                        edited()
                    },
                    time.hour,
                    time.minute,
                    DateFormat.is24HourFormat(context),
                ).show()
            }) {
                Text(stringResource(if (isStart) R.string.push_quiet_start else R.string.push_quiet_end, time.format(format)))
            }
        }
        Text(stringResource(R.string.push_quiet_zone, zone.id), style = MaterialTheme.typography.bodySmall)
        if (start == end) Text(stringResource(R.string.push_quiet_invalid), color = MaterialTheme.colorScheme.error)
    }
    if (failed) {
        Text(stringResource(R.string.push_quiet_failed), color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = {
            failed = false
            pending = QuietHoursEdit(if (enabled) quietHoursPreference(start, end, zone) else null, retry = true)
        }) {
            Text(stringResource(R.string.organisation_discovery_retry))
        }
    } else if (pending != null) {
        Text(stringResource(R.string.push_quiet_saving), style = MaterialTheme.typography.bodySmall)
    } else if (saved) {
        Text(stringResource(R.string.push_quiet_saved), style = MaterialTheme.typography.bodySmall)
    }
}

private fun parseQuietTime(value: String?, default: LocalTime): LocalTime =
    value?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: default
