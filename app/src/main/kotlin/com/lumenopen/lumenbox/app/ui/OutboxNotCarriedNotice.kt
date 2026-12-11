package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.lumenopen.lumenbox.app.R

/**
 * What was saved is in the outbox, and WorkManager would not take the asking to carry it
 * (`INV-2955`): said where the person is, with the asking made again on their word. The outbox is
 * carried besides when the person next syncs in the app.
 */
@Composable
internal fun OutboxNotCarriedNotice(onCarryAgain: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("outbox-not-carried"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.outbox_not_carried),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = onCarryAgain,
            modifier = Modifier.testTag("outbox-carry-again"),
        ) {
            Text(stringResource(R.string.outbox_carry_again))
        }
    }
}
