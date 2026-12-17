package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.AppPushProvider
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.push.DevicePushSyncCoordinator
import com.lumenopen.lumenbox.push.PushNotificationLevel
import com.lumenopen.lumenbox.storage.InstallationStore
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PushPreferencesSectionCard(
    connectionId: String,
    isOnline: Boolean,
    store: InstallationStore,
    pushSyncCoordinator: DevicePushSyncCoordinator?,
    // 「去开通知等级」 brings the person here from the diagnosis page (INV-2763): the levels are
    // marked until one is chosen.
    levelsHighlighted: Boolean = false,
    onLevelsChosen: () -> Unit = {},
    // Bumped when preferences change outside this card (e.g. the master switch) so selected chip
    // and Sync now never act on a stale preference (`INV-2763`).
    revision: Int = 0,
    onLevelSaved: () -> Unit = {},
    modifier: Modifier = Modifier,
    includesNativeChannel: Boolean = AppPushProvider.includesNativeChannel,
    quietHoursSync: QuietHoursSync? = null,
) {
    if (pushSyncCoordinator == null) return
    val scope = rememberCoroutineScope()
    var prefs by remember(connectionId, revision) {
        mutableStateOf(pushSyncCoordinator.readPreferences(connectionId))
    }
    var redactLockScreen by remember(connectionId) {
        mutableStateOf(store.findById(connectionId)?.redactLockScreenNotifications ?: false)
    }
    var syncNotice by remember(connectionId) { mutableStateOf<String?>(null) }
    val syncedToApi = stringResource(R.string.push_synced_api)
    val savedLocally = stringResource(
        if (includesNativeChannel) R.string.push_saved_local else R.string.push_preferences_saved_on_phone,
    )
    val manualSyncSuccess = if (includesNativeChannel) stringResource(R.string.push_sync_success) else syncedToApi
    val manualSyncFailure = stringResource(
        if (includesNativeChannel) R.string.push_sync_no_token else R.string.push_background_unavailable,
    )

    Card(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (levelsHighlighted) {
                    Modifier.border(
                        BorderStroke(2.dp, MaterialTheme.colorScheme.primary),
                        MaterialTheme.shapes.medium,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(
                    if (includesNativeChannel) R.string.push_wake_only_title else R.string.push_background_unavailable,
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                stringResource(
                    if (includesNativeChannel) R.string.push_wake_only_description else R.string.push_background_check_app,
                ),
                style = MaterialTheme.typography.bodySmall,
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val options = listOf(
                    PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS to stringResource(R.string.push_level_needs_you_and_completions),
                    PushNotificationLevel.NEEDS_YOU_ONLY to stringResource(R.string.push_level_needs_you_only),
                    PushNotificationLevel.OFF to stringResource(R.string.push_level_off),
                )
                for ((lvl, label) in options) {
                    FilterChip(
                        selected = prefs.level == lvl,
                        onClick = {
                            val updated = prefs.copy(level = lvl)
                            prefs = updated
                            onLevelsChosen()
                            pushSyncCoordinator.savePreferencesLocal(connectionId, updated)
                            onLevelSaved()
                            if (isOnline) {
                                scope.launch {
                                    // Local preferences were just persisted above; sync reads the latest stored state inside the coordinator lock.
                                    val synced = runCatching {
                                        pushSyncCoordinator.syncConnectionPush(connectionId)
                                    }.getOrDefault(false)
                                    syncNotice = if (synced) {
                                        syncedToApi
                                    } else {
                                        savedLocally
                                    }
                                }
                            }
                        },
                        modifier = Modifier.testTag("me-push-level-${lvl.name.lowercase()}"),
                        label = { Text(label) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.push_redact_title), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.push_redact_description), style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = redactLockScreen,
                    onCheckedChange = { checked ->
                        redactLockScreen = checked
                        store.updateLockScreenRedaction(connectionId, checked)
                    },
                )
            }

            if (isOnline) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val ok = runCatching { pushSyncCoordinator.syncConnectionPush(connectionId) }
                                .getOrDefault(false)
                            syncNotice = if (ok) {
                                manualSyncSuccess
                            } else {
                                manualSyncFailure
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.push_sync_now))
                }
            }

            QuietHoursEditor(
                connectionId,
                prefs.quietHours,
                quietHoursSync ?: remember(connectionId, scope) { QuietHoursSync(scope) },
                saveLocal = { quietHours ->
                    val updated = pushSyncCoordinator.readPreferences(connectionId).copy(quietHours = quietHours)
                    pushSyncCoordinator.savePreferencesLocal(connectionId, updated)
                    prefs = updated
                },
                sync = {
                    pushSyncCoordinator.readPreferences(connectionId).level == PushNotificationLevel.OFF ||
                        (isOnline && pushSyncCoordinator.syncConnectionPush(connectionId))
                },
            )

            syncNotice?.let { msg ->
                Text(msg, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
