package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import java.time.OffsetDateTime

/**
 * The two decisions that ask a question first (INV-2762): putting work off picks when to be asked
 * again, and stopping it says what will happen before it happens. Both the 「需要你」 rows and the
 * task's detail open them, so they are written once.
 */

/** The moments a put-off can ask again at; the first is picked. */
internal enum class PutOffChoice(val labelRes: Int, val hoursFromNow: Long) {
    IN_AN_HOUR(R.string.work_detail_put_off_in_an_hour, 1),
    TOMORROW(R.string.work_detail_put_off_tomorrow, 24),
    IN_A_WEEK(R.string.work_detail_put_off_in_a_week, 24 * 7),
}

/**
 * Puts the work off until the moment picked here (`WorkDecision.until`); the server asks again at
 * it. `onPick` is handed the moment as the contract writes a time.
 */
@Composable
internal fun PutOffDialog(onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var picked by remember { mutableIntStateOf(0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.work_detail_put_off_title)) },
        text = {
            Column {
                PutOffChoice.entries.forEachIndexed { index, choice ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = picked == index, onClick = { picked = index })
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = picked == index, onClick = { picked = index })
                        Text(stringResource(choice.labelRes), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val until = OffsetDateTime.now().plusHours(PutOffChoice.entries[picked].hoursFromNow)
                onPick(until.toString())
            }) {
                Text(stringResource(R.string.work_detail_put_off_confirm))
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text(stringResource(R.string.pairing_cancel))
            }
        },
    )
}

/** Says what will happen and stops the work once the person says so. */
@Composable
internal fun StopConfirmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    busy: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.work_detail_stop_title)) },
        text = { Text(stringResource(R.string.work_detail_stop_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !busy, modifier = Modifier.testTag("task-decide-stop")) {
                Text(stringResource(R.string.work_detail_decide_stop))
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss, enabled = !busy) {
                Text(stringResource(R.string.pairing_cancel))
            }
        },
    )
}
