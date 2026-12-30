package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.roster.OthersInboxRead
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationPresence
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.NeedsYouProjection
import kotlinx.coroutines.delay

internal fun canOpenOfflineData(store: InstallationStore, installationId: String): Boolean =
    try {
        store.openOfflineStore(installationId)
        true
    } catch (_: Exception) {
        false
    }

internal const val OTHERS_INBOX_EVERY_MILLIS = 20_000L

/** Reads the other installations' inboxes once, and again after each pause while there are [others]. */
internal suspend fun readOthersWhileShown(
    others: Boolean,
    pause: suspend () -> Unit = { delay(OTHERS_INBOX_EVERY_MILLIS) },
    read: suspend () -> Unit,
) {
    read()
    while (others) {
        pause()
        read()
    }
}

internal suspend fun refreshOtherInstallationInboxes(
    projections: List<NeedsYouProjection>,
    activeId: String?,
    refresh: suspend (NeedsYouProjection) -> Boolean,
): Set<String> = buildSet {
    for (projection in projections) {
        val reachable = projection.presence is InstallationPresence.OnlineDirect ||
            projection.presence is InstallationPresence.OnlineRelay
        if (projection.installationId != activeId && reachable &&
            OthersInboxRead.read { refresh(projection) }.getOrNull() != true
        ) {
            add(projection.installationId)
        }
    }
}

@Composable
internal fun InstallationReadFailure(
    message: String,
    recoveryAction: (@Composable () -> Unit)? = null,
    onRetry: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(message, color = MaterialTheme.colorScheme.onErrorContainer)
            OutlinedButton(onClick = onRetry) {
                Text(stringResource(R.string.organisation_discovery_retry))
            }
            recoveryAction?.invoke()
        }
    }
}

@Composable
internal fun OfflineInstallationRemoval(installation: NeedsYouProjection, onRemove: () -> Unit) {
    val personal = installation.kind == InstallationConnection.Kind.PERSONAL_MAC
    var confirm by remember(installation.installationId) { mutableStateOf(false) }
    OutlinedButton(onClick = { confirm = true }, modifier = Modifier.testTag("offline-installation-remove")) {
        Text(stringResource(if (personal) R.string.shell_unpair_personal_mac_button else R.string.me_org_sign_out))
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = {
                Text(stringResource(
                    if (personal) R.string.shell_unpair_title else R.string.me_org_sign_out_confirm_title,
                    installation.displayName,
                ))
            },
            text = { Text(stringResource(if (personal) R.string.shell_unpair_message else R.string.me_org_sign_out_confirm_message)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirm = false
                        onRemove()
                    },
                    modifier = Modifier.testTag("offline-installation-remove-confirm"),
                ) { Text(stringResource(if (personal) R.string.shell_unpair_confirm else R.string.me_org_sign_out_confirm_yes)) }
            },
            dismissButton = {
                OutlinedButton(onClick = { confirm = false }) { Text(stringResource(R.string.pairing_cancel)) }
            },
        )
    }
}
