package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.NeedsYouProjection

/** An account about to be left, and how much the person wrote in it that was never sent. */
internal data class AccountLeaving(val account: NeedsYouProjection, val unsent: Int)

/** An organisation is signed out of, a Mac is disconnected: the same word on the button that asks, in the question and on its answer. */
@Composable
internal fun leaveWord(kind: InstallationConnection.Kind): String = stringResource(
    if (kind == InstallationConnection.Kind.PERSONAL_MAC) R.string.me_leave_mac_yes else R.string.me_leave_org_yes,
)

@Composable
internal fun leaveButton(account: NeedsYouProjection): String = stringResource(
    if (account.kind == InstallationConnection.Kind.PERSONAL_MAC) R.string.me_leave_mac else R.string.me_leave_org,
    account.displayName,
)

/** Asked once, wherever leaving starts: what goes, what stays, and how much was never sent. */
@Composable
internal fun LeaveAccountQuestion(leaving: AccountLeaving, onDismiss: () -> Unit, onLeave: () -> Unit) {
    val account = leaving.account
    val mac = account.kind == InstallationConnection.Kind.PERSONAL_MAC
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("leave-account"),
        title = { Text(stringResource(if (mac) R.string.me_leave_mac_title else R.string.me_leave_org_title, account.displayName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(if (mac) R.string.me_leave_mac_message else R.string.me_leave_org_message))
                if (leaving.unsent > 0) {
                    Text(
                        stringResource(R.string.me_leave_unsent, leaving.unsent),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("leave-account-unsent"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onLeave, modifier = Modifier.testTag("leave-account-confirm")) {
                Text(leaveWord(account.kind), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.pairing_cancel)) } },
    )
}
