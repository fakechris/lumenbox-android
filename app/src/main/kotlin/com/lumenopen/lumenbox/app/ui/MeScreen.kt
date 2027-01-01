package com.lumenopen.lumenbox.app.ui

import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.border
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.lumenopen.lumenbox.app.health.HealthApplication
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.AppPushProvider
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.security.DeviceAuthCapabilityProbe
import com.lumenopen.lumenbox.app.security.MeAppLockController
import com.lumenopen.lumenbox.app.words.buttonRes
import com.lumenopen.lumenbox.app.words.labelRes
import com.lumenopen.lumenbox.app.words.nameRes
import com.lumenopen.lumenbox.app.words.sentence
import com.lumenopen.lumenbox.app.words.sentenceRes
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.conversation.UnsentWords
import com.lumenopen.lumenbox.me.ConnectionFailure
import com.lumenopen.lumenbox.me.ConnectionStatus
import com.lumenopen.lumenbox.me.ConnectionStatuses
import com.lumenopen.lumenbox.me.NotificationDiagnosis
import com.lumenopen.lumenbox.me.NotificationFacts
import com.lumenopen.lumenbox.me.StageFix
import com.lumenopen.lumenbox.me.StageReading
import com.lumenopen.lumenbox.me.StageVerdict
import com.lumenopen.lumenbox.push.DevicePushSyncCoordinator
import com.lumenopen.lumenbox.push.PushNotificationLevel
import com.lumenopen.lumenbox.push.PushSwitchOutcome
import com.lumenopen.lumenbox.security.DeviceAuthCapability
import com.lumenopen.lumenbox.session.PairedDeviceSummary
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.session.JoinState
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.NeedsYouProjection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The 「我」 tab, one screen for both installation kinds (`INV-2763`): what differs between a
 * personal Mac and an organisation is read from [installation], [macStateFor] and the pane's own
 * [connectionFailure]; the sections — 账号 · 通知 · 排障 · 外观 · 安全 · 设备 — are
 * written once here. Every sentence comes from the resources; there is no 「连接失败」: each
 * connection status says what is the case, and the next thing to do stands beside it.
 */
@Composable
internal fun MeScreen(
    serverCheck: @Composable () -> Unit = {},
    installationId: String,
    store: InstallationStore,
    projections: List<NeedsYouProjection>,
    installation: InstallationContext,
    pushSyncCoordinator: DevicePushSyncCoordinator?,
    macStateFor: @Composable (String) -> PersonalMacSessionState?,
    appearance: MeAppearanceState?,
    appLock: MeAppLockController?,
    connectionFailure: ConnectionFailure?,
    quietHoursSync: QuietHoursSync,
    onScan: () -> Unit = {},
    onAddOrganisation: () -> Unit = {},
    onOrganisationSignInAgain: (serverOrigin: String) -> Unit = {},
    // Leaves an account, the one shown or another, once the person said yes (`INV-2763`).
    onLeave: (installationId: String) -> Unit = {},
    // An account asked for and not approved yet, and the way to its page.
    joining: JoinState? = null,
    onOpenJoining: () -> Unit = {},
    draftsIn: (installationId: String) -> Int = { 0 },
    onSwitch: (String) -> Unit,
    onReconnect: () -> Unit = {},
    // Re-syncs the active organisation and refreshes its device list.
    onSyncOrganisation: (() -> Unit)? = null,
    organisationDevices: List<PairedDeviceSummary> = emptyList(),
    onRevokeOrganisationDevice: (deviceId: String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Do not restore another visit's scroll offset above the newly selected account.
    val scrollState = remember(installationId) { ScrollState(0) }
    var showDiagnosis by remember(installationId) { mutableStateOf(false) }
    // What the 通知 section stands at inside the scroll, so 「去开通知等级」 can bring it up.
    var notificationsOffset by remember(installationId) { mutableStateOf(0f) }
    var expanded by remember(installationId) { mutableStateOf(false) }
    var highlightLevels by remember(installationId) { mutableStateOf(false) }

    // What the 通知 section's every-installation switch ended up telling.
    var switchOutcome by remember(installationId) { mutableStateOf<PushSwitchOutcome?>(null) }

    // The facts 「为什么没收到通知」 reads when it opens, and again after 再告诉一次安装.
    var facts by remember(installationId) { mutableStateOf<NotificationFacts?>(null) }
    var factsRevision by remember(installationId) { mutableIntStateOf(0) }
    // Bumped whenever any push level is saved (master switch or card chip) so both stay in sync (`INV-2763`).
    var pushRevision by remember(installationId) { mutableIntStateOf(0) }

    // The watermark of each installation's offline cache, read once per roster.
    var watermarks by remember(projections) { mutableStateOf<Map<String, Long>>(emptyMap()) }
    LaunchedEffect(projections) {
        watermarks = projections.associate { projection ->
            projection.installationId to (runCatching {
                store.openOfflineStore(projection.installationId).durableSeq()
            }.getOrNull() ?: 0L)
        }
    }

    // The account the person asked to leave, and what was never sent in it, counted before it is asked.
    var leaving by remember(installationId) { mutableStateOf<AccountLeaving?>(null) }
    fun askToLeave(account: NeedsYouProjection) {
        scope.launch {
            val unsent = withContext(Dispatchers.IO) { UnsentWords.count(store, account.installationId) }
            leaving = AccountLeaving(account, unsent + draftsIn(account.installationId))
        }
    }
    // A device whose sign-in the person asked to end: asked about once, whichever list it is in.
    var pendingDeviceRemoval by remember(installationId) { mutableStateOf<PairedDeviceSummary?>(null) }

    // The pane knows the last failure of its own installation's refresh; no other's.
    val lastFailures = if (connectionFailure != null) {
        mapOf(installationId to connectionFailure)
    } else {
        emptyMap()
    }
    val macStates = projections.filter { it.kind == InstallationConnection.Kind.PERSONAL_MAC }
        .associate { it.installationId to macStateFor(it.installationId) }
    fun statusOf(projection: NeedsYouProjection): ConnectionStatus =
        if (projection.kind == InstallationConnection.Kind.PERSONAL_MAC) {
            liveMacStatus(projection.installationId, macStates[projection.installationId])
        } else {
            ConnectionStatuses.of(projection.presence, lastFailures[projection.installationId])
        }

    LaunchedEffect(showDiagnosis, installationId, factsRevision) {
        if (!showDiagnosis) return@LaunchedEffect
        facts = readNotificationFacts(context, installation, installationId, pushSyncCoordinator)
    }
    // Returning from system settings (notification permission, language) re-reads diagnosis facts.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, showDiagnosis, installationId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && showDiagnosis) factsRevision += 1
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun turnLevelOn() {
        showDiagnosis = false
        highlightLevels = true
        expanded = true
        scope.launch { scrollState.animateScrollTo(notificationsOffset.toInt().coerceAtLeast(0)) }
    }

    if (showDiagnosis) {
        BackHandler { showDiagnosis = false }
        val readings = facts?.let { NotificationDiagnosis.check(it) } ?: emptyList()
        MeNotificationDiagnosisPage(
            serverCheck = serverCheck,
            readings = readings,
            stoppedAt = NotificationDiagnosis.stoppedAt(readings),
            onBack = { showDiagnosis = false },
            onFix = { fix ->
                when (fix) {
                    StageFix.TELL_THE_INSTALLATION_AGAIN -> scope.launch {
                        runCatching { pushSyncCoordinator?.syncConnectionPush(installationId) }
                        factsRevision += 1
                    }
                    StageFix.TURN_THE_LEVEL_ON -> turnLevelOn()
                    else -> openFixExternally(context, fix)
                }
            },
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        var managing by remember(installationId) { mutableStateOf(false) }
        BackHandler(enabled = managing) { managing = false }
        MeSectionCard(
            tag = "me-section-installations",
            title = R.string.me_section_account_title,
        ) {
            for ((index, projection) in projections.sortedByDescending { it.installationId == installationId }.withIndex()) {
                if (index > 0) HorizontalDivider()
                val status = statusOf(projection)
                val own = projection.installationId == installationId
                MeInstallationRow(
                    projection = projection,
                    status = status,
                    ownInstallation = own,
                    onSwitch = { onSwitch(projection.installationId) },
                    onAction = {
                        when (status) {
                            ConnectionStatus.SignInExpired ->
                                store.findById(installationId)?.serverOriginOrRelayUrl?.let(onOrganisationSignInAgain)
                            ConnectionStatus.Reconnecting, is ConnectionStatus.Away -> onReconnect()
                            ConnectionStatus.NotSetUp ->
                                if (projection.kind == InstallationConnection.Kind.PERSONAL_MAC) {
                                    onScan()
                                } else {
                                    onAddOrganisation()
                                }
                            else -> Unit
                        }
                    },
                    onLeave = { askToLeave(projection) },
                )
                if (own && installation is InstallationContext.Organisation) {
                    MeOrganisationMember(installation, store, onOrganisationSignInAgain)
                }
            }
            if (joining != null && joining !is JoinState.LetIn) {
                HorizontalDivider()
                JoinWaitRow(joining, onOpenJoining)
            }
        }

        // 2 · 通知: one switch for every installation, this installation's preferences, and why no
        // notification arrives.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("me-section-notifications")
                .onGloballyPositioned { notificationsOffset = it.positionInParent().y },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val nativePush = AppPushProvider.includesNativeChannel
            val showPreferences = nativePush || expanded
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(if (nativePush) R.string.me_section_notifications_title else R.string.push_background_unavailable),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (!nativePush) {
                        Text(stringResource(R.string.push_background_check_app), style = MaterialTheme.typography.bodyMedium)
                        if (pushSyncCoordinator != null) {
                            OutlinedButton(
                                onClick = {
                                    expanded = !showPreferences
                                    highlightLevels = false
                                },
                                modifier = Modifier.testTag("me-show-preferences"),
                            ) {
                                Text(stringResource(if (showPreferences) R.string.me_hide_preferences else R.string.me_show_preferences))
                            }
                        }
                    }
                    if (pushSyncCoordinator != null && showPreferences) {
                        val anyOn = remember(projections, pushRevision) {
                            projections.any {
                                pushSyncCoordinator.readPreferences(it.installationId).level != PushNotificationLevel.OFF
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().testTag("me-push-all-row"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(R.string.me_push_all_label),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = anyOn,
                                onCheckedChange = { wanted ->
                                    switchOutcome = null
                                    scope.launch {
                                        // Refresh the card and master switch immediately after local preferences
                                        // are saved, before awaiting network sync, so chips never show a stale level.
                                        switchOutcome = if (wanted) {
                                            pushSyncCoordinator.restoreAll(onLocalSaved = { pushRevision += 1 })
                                        } else {
                                            pushSyncCoordinator.turnAllOff(onLocalSaved = { pushRevision += 1 })
                                        }
                                        pushRevision += 1
                                    }
                                },
                                modifier = Modifier.testTag("me-push-all-switch"),
                            )
                        }
                        switchOutcome?.let { outcome ->
                            val count = outcome.notTold.size
                            Text(
                                text = if (!nativePush) {
                                    stringResource(R.string.push_preferences_saved_on_phone)
                                } else if (count == 0) {
                                    stringResource(R.string.me_push_all_told)
                                } else {
                                    pluralStringResource(R.plurals.me_push_all_not_told, count, count)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("me-push-all-outcome"),
                            )
                        }
                    }
                }
            }
            if (showPreferences) PushPreferencesSectionCard(
                connectionId = installationId,
                isOnline = installation.online,
                store = store,
                pushSyncCoordinator = pushSyncCoordinator,
                quietHoursSync = quietHoursSync,
                levelsHighlighted = highlightLevels,
                onLevelsChosen = { highlightLevels = false },
                revision = pushRevision,
                onLevelSaved = { switchOutcome = null; pushRevision += 1 },
                modifier = Modifier.testTag("me-push-card"),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("me-diagnosis-entry")
                    .clickable { showDiagnosis = true }
                    .padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.me_diagnosis_entry), style = MaterialTheme.typography.bodyMedium)
            }
        }

        // 3 · 排障: the sync watermark of each installation, and the diagnostics bundle.
        MeSectionCard(tag = "me-section-troubleshooting", title = R.string.me_section_troubleshooting_title) {
            HealthSettings()
            var exportFailed by remember(installationId) { mutableStateOf(false) }
            for (projection in projections) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("me-watermark-${projection.installationId}"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(projection.displayName, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text(
                        stringResource(R.string.me_sync_watermark, watermarks[projection.installationId] ?: 0L),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            OutlinedButton(
                onClick = {
                    exportFailed = false
                    scope.launch {
                        val file = MeDiagnostics.export(
                            context = context,
                            store = store,
                            statusOf = { connection ->
                                projections.firstOrNull { it.installationId == connection.id }
                                    ?.let(::statusOf)
                                    ?: ConnectionStatuses.of(connection.presence, lastFailures[connection.id])
                            },
                            pushLevelOf = MeDiagnostics.pushLevelOf(pushSyncCoordinator),
                        )
                        if (file == null || !MeDiagnostics.share(context, file)) {
                            exportFailed = true
                        }
                    }
                },
                modifier = Modifier.testTag("me-export-diagnostics"),
            ) {
                Text(stringResource(R.string.me_export_diagnostics))
            }
            if (exportFailed) {
                Text(stringResource(R.string.me_diagnostics_export_failed), style = MaterialTheme.typography.bodySmall)
            }
        }

        // 4 · 外观: theme, text size and language.
        AppearanceSectionCard(
            appearance = appearance,
            modifier = Modifier.fillMaxWidth().testTag("me-section-appearance"),
        )

        // 5 · 安全: the app lock, and where the credentials live.
        MeSectionCard(tag = "me-section-security", title = R.string.me_section_security_title) {
            if (appLock != null) {
                var refusedNoLock by remember(installationId) { mutableStateOf(false) }
                Row(
                    modifier = Modifier.fillMaxWidth().testTag("me-app-lock-row"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.me_app_lock_switch),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = appLock.lockEnabled,
                        onCheckedChange = { wanted ->
                            refusedNoLock = false
                            if (!wanted) {
                                appLock.disable()
                            } else if (DeviceAuthCapabilityProbe.probe(context) == DeviceAuthCapability.UNSECURED) {
                                // No lock credential to ask: the switch refuses, and says what is
                                // the case and what to do. Nothing here was changed.
                                refusedNoLock = true
                            } else {
                                scope.launch {
                                    if (appLock.askCredential?.invoke() == true) appLock.enable()
                                }
                            }
                        },
                        modifier = Modifier.testTag("me-app-lock-switch"),
                    )
                }
                if (refusedNoLock) {
                    Text(
                        stringResource(R.string.me_app_lock_no_lock),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("me-app-lock-refused"),
                    )
                }
            }
            Text(stringResource(R.string.me_security_details), style = MaterialTheme.typography.bodySmall)
        }

        MeSectionCard(
            tag = "me-section-devices",
            title = R.string.me_section_devices_title,
            action = {
                TextButton(onClick = { managing = !managing }, modifier = Modifier.testTag("me-manage-devices")) {
                    Text(stringResource(if (managing) R.string.me_done else R.string.me_manage))
                }
            },
        ) {
            if (installation is InstallationContext.Organisation && onSyncOrganisation != null) {
                TextButton(onClick = onSyncOrganisation, modifier = Modifier.testTag("me-devices-refresh")) {
                    Text(stringResource(R.string.shell_refresh))
                }
            }
            when (installation) {
                is InstallationContext.Organisation -> MeOrganisationDevices(
                    devices = organisationDevices,
                    onRevoke = { pendingDeviceRemoval = it },
                    managing = managing,
                )
                is InstallationContext.PersonalMac -> MePersonalDevices(
                    managing = managing,
                    installation = installation,
                    onRevoke = { pendingDeviceRemoval = it },
                )
            }
        }

        // 7 · the last thing on the page: leaving the account it is about.
        projections.firstOrNull { it.installationId == installationId }?.let { account ->
            OutlinedButton(
                onClick = { askToLeave(account) },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth().testTag("me-sign-out"),
            ) { Text(leaveButton(account)) }
        }
    }

    pendingDeviceRemoval?.let { device ->
        val thisPhone = device.isCurrentDevice
        AlertDialog(
            onDismissRequest = { pendingDeviceRemoval = null },
            title = {
                Text(
                    if (thisPhone) {
                        stringResource(R.string.me_leave_org_title, projections.firstOrNull { it.installationId == installationId }?.displayName.orEmpty())
                    } else {
                        stringResource(R.string.me_device_remove_confirm_title, device.name)
                    },
                )
            },
            text = {
                Text(stringResource(if (thisPhone) R.string.me_leave_org_message else R.string.me_device_remove_confirm_message))
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeviceRemoval = null
                        when (installation) {
                            is InstallationContext.Organisation -> onRevokeOrganisationDevice(device.id)
                            is InstallationContext.PersonalMac -> installation.onRevokeDevice(device.id)
                        }
                    },
                    modifier = Modifier.testTag("me-device-remove-confirm"),
                ) { Text(stringResource(if (thisPhone) R.string.me_leave_org_yes else R.string.shell_remove)) }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingDeviceRemoval = null }) { Text(stringResource(R.string.pairing_cancel)) }
            },
        )
    }

    leaving?.let { asked ->
        LeaveAccountQuestion(asked, onDismiss = { leaving = null }) {
            leaving = null
            onLeave(asked.account.installationId)
        }
    }
}

@Composable
private fun MeOrganisationMember(
    organisation: InstallationContext.Organisation,
    store: InstallationStore,
    onSignInAgain: (String) -> Unit,
) {
    val installationId = organisation.projection.installationId
    val sessionId by remember(store, installationId) {
        store.observeOrganisationSession(installationId)
    }.collectAsState(initial = null)
    val activeSession = sessionId ?: return
    key(installationId, activeSession) {
        var name by remember { mutableStateOf<String?>(null) }
        var loading by remember { mutableStateOf(true) }
        var signInExpired by remember { mutableStateOf(false) }
        var attempt by remember { mutableIntStateOf(0) }

        LaunchedEffect(attempt) {
            try {
                name = organisation.coordinator.fetchMemberName(installationId, activeSession)
            } catch (err: CancellationException) {
                throw err
            } catch (err: Exception) {
                if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                    organisation.onAccessRemoved(organisation.projection.displayName)
                }
                signInExpired = ConnectionStatuses.failureOf(err) == ConnectionFailure.SIGN_IN_EXPIRED
            }
            loading = false
        }

        val member = name
        if (member != null) {
            Text(
                stringResource(R.string.me_org_member, member),
                modifier = Modifier.testTag("me-org-member"),
            )
        } else if (loading) {
            Text(stringResource(R.string.me_org_member_loading))
        } else if (signInExpired) {
            Text(stringResource(R.string.me_status_sign_in_expired))
            OutlinedButton(onClick = {
                store.findById(installationId)?.serverOriginOrRelayUrl?.let(onSignInAgain)
            }) {
                Text(stringResource(R.string.me_action_sign_in_again))
            }
        } else {
            Text(stringResource(R.string.me_org_member_unavailable))
            OutlinedButton(onClick = { loading = true; attempt += 1 }) {
                Text(stringResource(R.string.organisation_discovery_retry))
            }
        }
    }
}

/** One section of the tab: a card with its title, carrying its own test tag. */
@Composable
private fun MeSectionCard(
    tag: String,
    title: Int,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    action?.invoke()
                }
                content()
            }
        }
    }
}

// Stored presence can outlive a socket, including while an organisation is selected.
internal fun liveMacStatus(id: String, state: PersonalMacSessionState?): ConnectionStatus {
    val sessionId = when (state) {
        is PersonalMacSessionState.Online -> state.installationId
        is PersonalMacSessionState.Connecting -> state.installationId
        is PersonalMacSessionState.HostSleeping -> state.installationId
        is PersonalMacSessionState.Disconnected -> state.installationId
        else -> null
    }
    if (state == null || (sessionId != null && sessionId != id)) return ConnectionStatus.Away(null)
    return ConnectionStatuses.of(state)
}

/** One installation of the 账号 section: its name, how it connects, its sentence, its buttons. */
@Composable
private fun MeInstallationRow(
    projection: NeedsYouProjection,
    status: ConnectionStatus,
    ownInstallation: Boolean,
    onSwitch: () -> Unit,
    onAction: () -> Unit,
    onLeave: () -> Unit,
) {
    val context = LocalContext.current
    val lastSeenText = LocalFormats.relative(context, lastSeenOf(status))
    val switchLabel = stringResource(R.string.shell_switch)
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .testTag("me-installation-row-${projection.installationId}")
                .semantics { selected = ownInstallation }
                .then(if (!ownInstallation) Modifier.clickable(onClickLabel = switchLabel, role = Role.Button, onClick = onSwitch) else Modifier)
                .heightIn(min = 56.dp)
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    installationLabel(projection.displayName, projection.kind, stringResource(R.string.shell_installation_kind_organisation)),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    status.sentence(projection.kind, projection.displayName, lastSeenText),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("me-installation-status-${projection.installationId}"),
                )
            }
            Text(
                if (ownInstallation) stringResource(R.string.shell_installation_current) else switchLabel,
                style = MaterialTheme.typography.labelLarge,
                color = if (ownInstallation) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
            )
            // The account shown is left at the foot of the page; any other, here.
            if (!ownInstallation) {
                var menuOpen by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.testTag("me-more-${projection.installationId}")) {
                        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.me_account_more, projection.displayName))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(leaveWord(projection.kind), color = MaterialTheme.colorScheme.error) },
                            onClick = {
                                menuOpen = false
                                onLeave()
                            },
                            modifier = Modifier.testTag("me-remove-${projection.installationId}"),
                        )
                    }
                }
            }
        }
        // The next thing is the pane's own installation's to do: another installation's row keeps
        // its sentence, and the pane is switched to first.
        if (ownInstallation) {
            actionFor(status, projection.kind)?.let { res ->
                OutlinedButton(
                    onClick = onAction,
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Text(stringResource(res))
                }
            }
        }
    }
}

/** The next thing a status asks for, as a button's words; `null` when the sentence is all there is. */
private fun actionFor(status: ConnectionStatus, kind: InstallationConnection.Kind): Int? =
    when (status) {
        ConnectionStatus.SignInExpired -> R.string.me_action_sign_in_again
        ConnectionStatus.Reconnecting, is ConnectionStatus.Away -> R.string.shell_reconnect
        ConnectionStatus.NotSetUp ->
            if (kind == InstallationConnection.Kind.PERSONAL_MAC) R.string.me_action_pair else R.string.me_action_sign_in
        else -> null
    }

/** When the status last saw its installation, as it was read off the status. */
private fun lastSeenOf(status: ConnectionStatus): String? = when (status) {
    is ConnectionStatus.MacAsleep -> status.lastSeenAt
    is ConnectionStatus.Away -> status.lastSeenAt
    else -> null
}

/** An organisation's signed-in devices, as the old card listed them. */
@Composable
private fun MeOrganisationDevices(
    devices: List<PairedDeviceSummary>,
    onRevoke: (PairedDeviceSummary) -> Unit,
    managing: Boolean,
) {
    if (devices.isEmpty()) {
        Text(stringResource(R.string.shell_no_registered_devices), style = MaterialTheme.typography.bodySmall)
    } else {
        val thisPhoneTag = stringResource(R.string.shell_device_this_phone)
        for (dev in devices) {
            Row(
                modifier = Modifier.fillMaxWidth().testTag("me-device-row-${dev.id}"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val selfTag = if (dev.isCurrentDevice) thisPhoneTag else ""
                    Text("${dev.name}$selfTag", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        listOfNotNull(dev.platform, dev.lastSeenAt).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (managing) OutlinedButton(onClick = { onRevoke(dev) }, modifier = Modifier.testTag("me-device-remove-${dev.id}")) {
                    Text(
                        if (dev.isCurrentDevice) {
                            stringResource(R.string.shell_device_sign_out_this_phone)
                        } else {
                            stringResource(R.string.shell_device_revoke)
                        },
                    )
                }
            }
        }
    }
    Spacer(modifier = Modifier.height(4.dp))
}

/** A personal Mac's paired devices, with their refresh, as the old card listed them. */
@Composable
private fun MePersonalDevices(
    installation: InstallationContext.PersonalMac,
    managing: Boolean,
    onRevoke: (PairedDeviceSummary) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.shell_paired_devices), style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = installation.onRefreshDevices) {
            Text(stringResource(R.string.shell_refresh))
        }
    }
    val thisPhoneTag = stringResource(R.string.shell_device_this_phone)
    for (device in installation.pairedDevices) {
        Row(
            modifier = Modifier.fillMaxWidth().testTag("me-device-row-${device.id}"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val suffix = if (device.isCurrentDevice) thisPhoneTag else ""
                Text("${device.name}$suffix", style = MaterialTheme.typography.bodyMedium)
                Text(
                    listOfNotNull(device.platform, device.lastSeenAt).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (managing && !device.isCurrentDevice && installation.online) {
                OutlinedButton(onClick = { onRevoke(device) }, modifier = Modifier.testTag("me-device-remove-${device.id}")) {
                    Text(stringResource(R.string.shell_remove))
                }
            }
        }
    }
}

/**
 * What this phone can see of every link a notification passes, read at once (`INV-2763`).
 */
private suspend fun readNotificationFacts(
    context: Context,
    installation: InstallationContext,
    connectionId: String,
    pushSyncCoordinator: DevicePushSyncCoordinator?,
): NotificationFacts {
    val preferences = pushSyncCoordinator?.readPreferences(connectionId)
    return NotificationFacts(
        systemPermissionGranted = NotificationManagerCompat.from(context).areNotificationsEnabled(),
        pushTokenPresent = if (pushSyncCoordinator == null) {
            false
        } else {
            runCatching { pushSyncCoordinator.ensureCapabilityToken() }.getOrNull() != null
        },
        installationTold = pushSyncCoordinator?.installationTold(connectionId) ?: false,
        level = preferences?.level ?: PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS,
        inQuietHoursNow = MeQuietHours.inQuietHoursNow(preferences?.quietHours),
        installationReachable = installation.online,
    )
}

/** The way out of 「为什么没收到通知」 for the fixes that leave the app for the system's settings. */
private fun openFixExternally(context: Context, fix: StageFix) {
    val intent = when (fix) {
        StageFix.OPEN_SYSTEM_NOTIFICATION_SETTINGS ->
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        // The focus mode's own page has no compile-time constant in recent SDKs; its action string
        // is what the system answers on every version this app runs on.
        StageFix.OPEN_FOCUS_SETTINGS -> Intent("android.settings.ZEN_MODE_SETTINGS")
        else -> return
    }
    runCatching { context.startActivity(intent) }
}

/** 「为什么没收到通知」: one row per link, in the order the notification passes them. */
@Composable
internal fun MeNotificationDiagnosisPage(
    serverCheck: @Composable () -> Unit = {},
    readings: List<StageReading>,
    stoppedAt: StageReading?,
    onBack: () -> Unit,
    onFix: (StageFix) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.me_diagnosis_title), style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = onBack, modifier = Modifier.testTag("me-diagnosis-back")) {
                Text(stringResource(R.string.me_diagnosis_back))
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                serverCheck()
                for (reading in readings) {
                    MeDiagnosisRow(reading = reading, stopped = reading == stoppedAt, onFix = onFix)
                }
            }
        }
    }
}

@Composable
private fun MeDiagnosisRow(
    reading: StageReading,
    stopped: Boolean,
    onFix: (StageFix) -> Unit,
) {
    val mark = when (reading.verdict) {
        StageVerdict.PASSES -> PASS_MARK
        StageVerdict.BLOCKED_HERE -> BLOCKED_MARK
        StageVerdict.CANNOT_SEE -> CANNOT_SEE_MARK
    }
    Column(modifier = Modifier.fillMaxWidth().testTag("me-diagnosis-row-${reading.stage.name.lowercase()}")) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(mark, style = MaterialTheme.typography.titleMedium)
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(reading.stage.nameRes()), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(reading.stage.sentenceRes()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (reading.verdict == StageVerdict.CANNOT_SEE) {
                Text(
                    stringResource(R.string.me_verdict_cannot_see),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("me-diagnosis-cannot-see"),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(reading.verdict.labelRes()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (stopped) {
                Text(
                    stringResource(R.string.me_diagnosis_stopped_here),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("me-diagnosis-stopped-here"),
                )
            }
        }
        val button = reading.fix.buttonRes()
        val sentenceRes = reading.fix.sentenceRes()
        when {
            button != null -> OutlinedButton(onClick = { onFix(reading.fix) }) {
                Text(stringResource(button))
            }
            sentenceRes != null -> Text(stringResource(sentenceRes), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The marks a row shows in place of an icon: they pass, they stop, they cannot be seen. */
private const val PASS_MARK = "✓"
private const val BLOCKED_MARK = "✕"
private const val CANNOT_SEE_MARK = "?"

@Composable
internal fun HealthSettings() {
    val app = LocalContext.current.applicationContext as? HealthApplication ?: return
    val settings = app.health.settings
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (settings.allowed) {
            HealthSwitch(stringResource(R.string.health_local), settings.enabled) {
                app.health.refresh(enabled = it)
            }
        }
        val origin = settings.origin
        val status = when {
            !settings.allowed -> stringResource(R.string.health_managed)
            !settings.enabled -> stringResource(R.string.health_off)
            settings.sharing && origin != null -> stringResource(R.string.health_sending, origin)
            settings.tracing -> stringResource(R.string.health_trace_status)
            else -> stringResource(R.string.health_device_only)
        }
        Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        if (settings.enabled) {
            HealthSwitch(stringResource(R.string.health_trace), settings.tracing) {
                app.health.refresh(tracing = it)
            }
            Text(
                stringResource(if (settings.tracing) R.string.health_trace_on else R.string.health_trace_off),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (settings.enabled && origin != null) {
            HealthSwitch(stringResource(R.string.health_share, origin), settings.sharing) {
                app.health.refresh(shareWith = if (it) origin else "")
            }
        }
        if (!settings.allowed) {
            Text(stringResource(R.string.health_clear), style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        Text(
            stringResource(if (settings.enabled) R.string.health_scope else R.string.health_scope_off),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(stringResource(R.string.health_detail), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.health_clear_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.health_clear), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun HealthSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null)
    }
}
