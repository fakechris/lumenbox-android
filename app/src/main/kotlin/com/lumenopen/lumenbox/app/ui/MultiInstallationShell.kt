package com.lumenopen.lumenbox.app.ui

import android.os.Build
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.security.ExplicitChallengeUiDialog
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.security.StepUpBiometricGateway
import com.lumenopen.lumenbox.auth.OAuthExchangeOutcome
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.conversation.ConversationHapticMoment
import com.lumenopen.lumenbox.conversation.ConversationHapticTriggerDetector
import com.lumenopen.lumenbox.conversation.HapticObservationSnapshot
import com.lumenopen.lumenbox.desktop.DesktopBinaryStreamOpener
import com.lumenopen.lumenbox.desktop.ReadOnlyDesktopSessionCoordinator
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.StepUpChallengeAuthenticator
import com.lumenopen.lumenbox.pairing.OrganisationDiscoveryConfirmationGate
import com.lumenopen.lumenbox.pairing.PairingQrDecoder
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import com.lumenopen.lumenbox.push.DevicePushSyncCoordinator
import com.lumenopen.lumenbox.push.LumenBoxDeepLinkRouter
import com.lumenopen.lumenbox.push.OpenDeepLinkTarget
import com.lumenopen.lumenbox.relay.TransportPathMode
import com.lumenopen.lumenbox.security.StepUpCancelledException
import com.lumenopen.lumenbox.security.StepUpSecurityPolicy
import com.lumenopen.lumenbox.session.OrganisationOnboardingState
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.session.handlePendingOAuthCallback
import com.lumenopen.lumenbox.session.PairedDeviceSummary
import com.lumenopen.lumenbox.session.PersonalMacSessionCoordinator
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationPresence
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.NeedsYouProjection
import com.lumenopen.lumenbox.storage.PersonalInstallationAlreadyExistsException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch

private sealed interface ActiveModal {
    data object None : ActiveModal
    data object PairPersonalMac : ActiveModal
    class AddOrganisation(val offerServerUrl: String? = null) : ActiveModal
}

private data class PendingOrganisationDestinationConfirmation(
    val serverUrl: String,
    val messageResourceId: Int,
)

/**
 * Primary consumer-grade bottom navigation destinations (`INV-2271`):
 * 1. `CONVERSATIONS` ("消息/会话")
 * 2. `NEEDS_YOU` ("待你决定")
 * 3. `RUNTIME` ("桌面/运行态" — switches cleanly between live desktop viewer and board/deliverables)
 * 4. `SETTINGS` ("设置")
 */
enum class WorkspacePrimaryDestination(val label: String, val glyph: String) {
    CONVERSATIONS("消息", "💬"),
    NEEDS_YOU("待你决定", "⚡"),
    RUNTIME("运行态", "🖥"),
    SETTINGS("设置", "⚙"),
}

private enum class RuntimeSubMode(val label: String) {
    DESKTOP("实时桌面"),
    BOARD_DELIVERABLES("看板与交付物"),
    ROUTINES("定时任务"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultiInstallationShell(
    store: InstallationStore,
    personalCoordinator: PersonalMacSessionCoordinator,
    organisationCoordinator: OrganisationSessionCoordinator,
    pushSyncCoordinator: DevicePushSyncCoordinator? = null,
    stepUpGateway: StepUpBiometricGateway? = null,
    pendingDeepLinkPairUri: String?,
    onConsumeDeepLinkPairUri: () -> Unit,
    pendingOAuthCallbackUri: String?,
    onConsumeOAuthCallbackUri: () -> Unit,
    pendingOpenDeepLinkTarget: OpenDeepLinkTarget? = null,
    onConsumeOpenDeepLinkTarget: () -> Unit = {},
    pendingExternalOrganisationUri: String? = null,
    onConsumeExternalOrganisationUri: () -> Unit = {},
) {
    val context = LocalContext.current
    val projections by store.projections.collectAsState()
    val activeId by store.activeInstallationId.collectAsState()
    val personalState by personalCoordinator.state.collectAsState()
    val orgOnboardingState by organisationCoordinator.onboardingState.collectAsState()
    val scope = rememberCoroutineScope()

    var activeModal by remember { mutableStateOf<ActiveModal>(ActiveModal.None) }
    var pairInitialUri by remember { mutableStateOf<String?>(null) }
    var startPairingWithCamera by remember { mutableStateOf(false) }
    var pairingBusy by remember { mutableStateOf(false) }
    var pairingError by remember { mutableStateOf<String?>(null) }
    val openOrganisationOffer: (String) -> Unit = { serverUrl ->
        if (orgOnboardingState !is OrganisationOnboardingState.ExchangingCode) {
            organisationCoordinator.resetOnboarding()
        }
        activeModal = ActiveModal.AddOrganisation(serverUrl)
    }
    var pendingOrganisationConfirmation by remember {
        mutableStateOf<PendingOrganisationDestinationConfirmation?>(null)
    }
    var externalOrganisationErrorMessage by remember { mutableStateOf<Int?>(null) }
    val externalOrganisationConfirmationGate = remember { OrganisationDiscoveryConfirmationGate() }
    fun requestOrganisationDestinationConfirmation(serverUrl: String, messageResourceId: Int) {
        externalOrganisationErrorMessage = null
        externalOrganisationConfirmationGate.offer(serverUrl)
        pendingOrganisationConfirmation = PendingOrganisationDestinationConfirmation(serverUrl, messageResourceId)
    }
    fun rejectExternalOrganisationLink(messageResourceId: Int) {
        pendingOrganisationConfirmation?.let { externalOrganisationConfirmationGate.cancel(it.serverUrl) }
        pendingOrganisationConfirmation = null
        externalOrganisationErrorMessage = messageResourceId
    }
    fun openPersonalPairing(uri: String) {
        pairInitialUri = uri
        startPairingWithCamera = false
        pairingError = null
        activeModal = ActiveModal.PairPersonalMac
    }
    var pairedDevices by remember { mutableStateOf<List<PairedDeviceSummary>>(emptyList()) }
    var globalBannerMessage by remember { mutableStateOf<String?>(null) }
    var routedOpenTarget by remember { mutableStateOf<OpenDeepLinkTarget?>(null) }

    // Track whether an immersive secondary conversation detail page is open so TopBar & BottomBar step aside cleanly
    var isImmersiveConversationOpen by remember { mutableStateOf(false) }

    data class PendingExplicitChallenge(
        val title: String,
        val subtitle: String,
        val expectedCode: String,
        val deferred: CompletableDeferred<String>,
    )
    var pendingExplicitChallenge by remember { mutableStateOf<PendingExplicitChallenge?>(null) }

    val explicitChallengeDialog = remember {
        ExplicitChallengeUiDialog { title, subtitle, expectedCode ->
            val deferred = CompletableDeferred<String>()
            pendingExplicitChallenge = PendingExplicitChallenge(title, subtitle, expectedCode, deferred)
            try {
                deferred.await()
            } finally {
                pendingExplicitChallenge = null
            }
        }
    }

    val personalStepUpAuthenticator: StepUpChallengeAuthenticator? = remember(stepUpGateway, context) {
        stepUpGateway?.let { gw ->
            StepUpChallengeAuthenticator { challenge, _ ->
                gw.signWithStepUp(
                    context = context,
                    title = context.getString(R.string.step_up_prompt_title),
                    subtitle = context.getString(R.string.step_up_prompt_subtitle),
                    challenge = challenge,
                    policy = StepUpSecurityPolicy.PERSONAL_DEFAULT,
                    explicitDialog = explicitChallengeDialog,
                )
            }
        }
    }

    val organisationStepUpAuthenticator: StepUpChallengeAuthenticator? = remember(stepUpGateway, context) {
        stepUpGateway?.let { gw ->
            StepUpChallengeAuthenticator { challenge, _ ->
                gw.signWithStepUp(
                    context = context,
                    title = context.getString(R.string.step_up_prompt_title),
                    subtitle = context.getString(R.string.step_up_prompt_subtitle),
                    challenge = challenge,
                    policy = StepUpSecurityPolicy.ORGANISATION_DEFAULT,
                    explicitDialog = explicitChallengeDialog,
                )
            }
        }
    }

    val hasPersonalMac = projections.any { it.kind == InstallationConnection.Kind.PERSONAL_MAC }
    val defaultDeviceName = remember {
        listOfNotNull(Build.MANUFACTURER?.takeIf { it.isNotBlank() }, Build.MODEL?.takeIf { it.isNotBlank() })
            .joinToString(" ")
            .ifBlank { "Android Phone" }
    }

    val selectedProjection = projections.firstOrNull { it.installationId == activeId }
        ?: projections.firstOrNull()

    LaunchedEffect(selectedProjection?.installationId) {
        isImmersiveConversationOpen = false
    }

    LaunchedEffect(pendingDeepLinkPairUri) {
        val uri = pendingDeepLinkPairUri ?: return@LaunchedEffect
        when (val outcome = PairingQrDecoder.evaluateDecodedText(uri)) {
            is QrScanOutcome.OrganisationOffer -> requestOrganisationDestinationConfirmation(
                outcome.serverUrl,
                R.string.organisation_pair_server_confirm_message,
            )
            is QrScanOutcome.OrganisationDiscoveryOffer -> requestOrganisationDestinationConfirmation(
                outcome.serverUrl,
                R.string.organisation_discovery_confirm_message,
            )
            is QrScanOutcome.RejectedOffer -> {
                if (outcome.code.startsWith("invalid_organisation_")) {
                    rejectExternalOrganisationLink(R.string.organisation_external_link_invalid)
                } else {
                    openPersonalPairing(uri)
                }
            }
            else -> openPersonalPairing(uri)
        }
        onConsumeDeepLinkPairUri()
    }

    LaunchedEffect(pendingExternalOrganisationUri) {
        val uri = pendingExternalOrganisationUri ?: return@LaunchedEffect
        when (val outcome = PairingQrDecoder.evaluateDecodedText(uri)) {
            is QrScanOutcome.OrganisationOffer -> requestOrganisationDestinationConfirmation(
                outcome.serverUrl,
                R.string.organisation_pair_server_confirm_message,
            )
            is QrScanOutcome.OrganisationDiscoveryOffer -> requestOrganisationDestinationConfirmation(
                outcome.serverUrl,
                R.string.organisation_discovery_confirm_message,
            )
            else -> rejectExternalOrganisationLink(R.string.organisation_external_link_invalid)
        }
        onConsumeExternalOrganisationUri()
    }

    LaunchedEffect(pendingOAuthCallbackUri) {
        val callbackUri = pendingOAuthCallbackUri
        if (!callbackUri.isNullOrBlank()) {
            if (activeModal !is ActiveModal.AddOrganisation) activeModal = ActiveModal.AddOrganisation()
            handlePendingOAuthCallback(
                callbackUri = callbackUri,
                onConsumed = onConsumeOAuthCallbackUri,
            ) { pendingCallbackUri ->
                organisationCoordinator.handleOAuthCallback(
                    callbackUriString = pendingCallbackUri,
                    deviceName = defaultDeviceName,
                )
            }.onSuccess { outcome ->
                if (outcome is OAuthExchangeOutcome.Authenticated) {
                    activeModal = ActiveModal.None
                }
            }
        }
    }

    LaunchedEffect(pendingOpenDeepLinkTarget, projections) {
        val openTarget = pendingOpenDeepLinkTarget ?: return@LaunchedEffect
        onConsumeOpenDeepLinkTarget()
        activeModal = ActiveModal.None
        val matched = LumenBoxDeepLinkRouter.resolveTargetConnection(store, openTarget)
        if (matched != null) {
            store.selectActiveInstallation(matched.id)
            routedOpenTarget = openTarget
        } else {
            globalBannerMessage = "收到钉钉/飞书卡片深链，但本机尚未登录对应服务器连接。"
        }
    }

    LaunchedEffect(personalState) {
        pairedDevices = if (personalState !is PersonalMacSessionState.Unpaired) {
            runCatching { personalCoordinator.refreshPairedDevices() }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
    }

    Scaffold(
        topBar = {
            if (!isImmersiveConversationOpen || activeModal != ActiveModal.None) {
                TopAppBar(
                    title = { Text("LumenBox") },
                    actions = {
                        if (activeModal == ActiveModal.None && selectedProjection != null) {
                            val openOrganisation = {
                                organisationCoordinator.resetOnboarding()
                                activeModal = ActiveModal.AddOrganisation()
                            }
                            if (!hasPersonalMac) {
                                var addMenuOpen by remember { mutableStateOf(false) }
                                val addLabel = stringResource(R.string.pairing_add_installation)
                                Box {
                                    IconButton(
                                        onClick = { addMenuOpen = true },
                                        modifier = Modifier.semantics { contentDescription = addLabel },
                                    ) {
                                        Text("⋮", style = MaterialTheme.typography.titleLarge)
                                    }
                                    DropdownMenu(expanded = addMenuOpen, onDismissRequest = { addMenuOpen = false }) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.pairing_connect_mac)) },
                                            onClick = {
                                                addMenuOpen = false
                                                pairInitialUri = null
                                                startPairingWithCamera = false
                                                pairingError = null
                                                activeModal = ActiveModal.PairPersonalMac
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.pairing_add_organisation)) },
                                            onClick = {
                                                addMenuOpen = false
                                                openOrganisation()
                                            },
                                        )
                                    }
                                }
                            } else {
                                OutlinedButton(
                                    onClick = openOrganisation,
                                    modifier = Modifier.padding(end = 8.dp),
                                ) {
                                    Text(stringResource(R.string.pairing_add_organisation))
                                }
                            }
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (val modal = activeModal) {
                ActiveModal.PairPersonalMac -> {
                    CameraQrPairingScreen(
                        initialPairingUri = pairInitialUri,
                        startWithCamera = startPairingWithCamera,
                        isBusy = pairingBusy,
                        externalError = pairingError,
                        onPairRequested = { qrUri, macName, devName ->
                            pairingBusy = true
                            pairingError = null
                            scope.launch {
                                try {
                                    personalCoordinator.pairAndConnect(
                                        qrUri = qrUri,
                                        displayName = macName,
                                        deviceName = devName,
                                    )
                                    activeModal = ActiveModal.None
                                    pairInitialUri = null
                                } catch (_: PersonalInstallationAlreadyExistsException) {
                                    pairingError = context.getString(R.string.pairing_already)
                                } catch (err: kotlinx.coroutines.CancellationException) {
                                    throw err
                                } catch (_: Exception) {
                                    pairingError = context.getString(R.string.pairing_failed)
                                } finally {
                                    pairingBusy = false
                                }
                            }
                        },
                        onCancel = {
                            activeModal = ActiveModal.None
                            pairInitialUri = null
                            pairingError = null
                        },
                        onOrganisationOffer = { serverUrl ->
                            requestOrganisationDestinationConfirmation(
                                serverUrl,
                                R.string.organisation_pair_server_confirm_message,
                            )
                        },
                        onOrganisationConfirmed = openOrganisationOffer,
                    )
                }

                is ActiveModal.AddOrganisation -> {
                    key(modal) {
                        OrganisationSignInScreen(
                            state = orgOnboardingState,
                            coordinator = organisationCoordinator,
                            onClose = { activeModal = ActiveModal.None },
                            initialServerUrl = modal.offerServerUrl,
                        )
                    }
                }

                ActiveModal.None -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        globalBannerMessage?.let { notice ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = notice,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                    OutlinedButton(onClick = { globalBannerMessage = null }) {
                                        Text("关闭")
                                    }
                                }
                            }
                        }

                        if (!isImmersiveConversationOpen && projections.size > 1) {
                            TopLevelInstallationSwitcherBar(
                                projections = projections,
                                activeInstallationId = activeId,
                                onSelectInstallation = { id -> store.selectActiveInstallation(id) },
                            )
                            HorizontalDivider()
                        }

                        if (selectedProjection == null) {
                            EmptyInstallationsPane(
                                onStartPersonalPairing = { scan ->
                                    pairInitialUri = null
                                    pairingError = null
                                    startPairingWithCamera = scan
                                    activeModal = ActiveModal.PairPersonalMac
                                },
                                onStartOrganisationSignIn = {
                                    organisationCoordinator.resetOnboarding()
                                    activeModal = ActiveModal.AddOrganisation()
                                },
                            )
                        } else if (selectedProjection.kind == InstallationConnection.Kind.PERSONAL_MAC) {
                            val inboxCoordinator = remember(selectedProjection.installationId, personalStepUpAuthenticator) {
                                NeedsYouInboxCoordinator(
                                    connectionId = selectedProjection.installationId,
                                    store = store,
                                    transportProvider = { personalCoordinator.activeApiTransport() },
                                    stepUpAuthenticator = personalStepUpAuthenticator,
                                    deviceIdProvider = { store.findById(selectedProjection.installationId)?.personalMetadata?.deviceId },
                                )
                            }
                            val conversationCoordinator = remember(selectedProjection.installationId) {
                                ConversationAndBoardCoordinator(
                                    connectionId = selectedProjection.installationId,
                                    store = store,
                                    transportProvider = { personalCoordinator.activeApiTransport() },
                                    sseConnectorProvider = {
                                        personalCoordinator.activeRelayMux()?.let { personalCoordinator.sseConnector() }
                                    },
                                )
                            }
                            val desktopCoordinator = remember(selectedProjection.installationId) {
                                ReadOnlyDesktopSessionCoordinator(
                                    connectionId = selectedProjection.installationId,
                                    store = store,
                                    transportProvider = { personalCoordinator.activeApiTransport() },
                                    streamOpenerProvider = {
                                        personalCoordinator.activeRelayMux()?.let {
                                            DesktopBinaryStreamOpener.overRelayMux(
                                                muxProvider = { personalCoordinator.activeRelayMux() },
                                            )
                                        }
                                    },
                                )
                            }
                            val lightManagementCoordinator = remember(selectedProjection.installationId) {
                                LightManagementCoordinator(
                                    connectionId = selectedProjection.installationId,
                                    store = store,
                                    transportProvider = { personalCoordinator.activeApiTransport() },
                                )
                            }
                            PersonalMacInstallationPane(
                                installationId = selectedProjection.installationId,
                                installationName = selectedProjection.displayName,
                                store = store,
                                state = personalState,
                                inboxCoordinator = inboxCoordinator,
                                conversationCoordinator = conversationCoordinator,
                                lightManagementCoordinator = lightManagementCoordinator,
                                desktopCoordinator = desktopCoordinator,
                                pushSyncCoordinator = pushSyncCoordinator,
                                routedOpenTarget = routedOpenTarget,
                                onConsumeRoutedOpenTarget = { routedOpenTarget = null },
                                onImmersiveConversationChanged = { isImmersiveConversationOpen = it },
                                pendingOfflineActions = personalCoordinator.pendingOfflineActionCount(),
                                pairedDevices = pairedDevices,
                                onReconnect = {
                                    scope.launch {
                                        runCatching { personalCoordinator.reconnect() }
                                    }
                                },
                                onRefreshDevices = {
                                    scope.launch {
                                        pairedDevices = runCatching { personalCoordinator.refreshPairedDevices() }
                                            .getOrDefault(pairedDevices)
                                    }
                                },
                                onRevokeDevice = { deviceId ->
                                    scope.launch {
                                        if (runCatching { personalCoordinator.revokePairedDevice(deviceId) }.getOrDefault(false)) {
                                            pairedDevices = runCatching { personalCoordinator.refreshPairedDevices() }
                                                .getOrDefault(emptyList())
                                        }
                                    }
                                },
                                onUnpairMac = {
                                    personalCoordinator.unpairLocalMac()
                                },
                            )
                        } else {
                            val inboxCoordinator = remember(selectedProjection.installationId, organisationStepUpAuthenticator) {
                                NeedsYouInboxCoordinator(
                                    connectionId = selectedProjection.installationId,
                                    store = store,
                                    transportProvider = {
                                        organisationCoordinator.transportForOrganisation(selectedProjection.installationId)
                                    },
                                    stepUpAuthenticator = organisationStepUpAuthenticator,
                                )
                            }
                            val conversationCoordinator = remember(selectedProjection.installationId) {
                                ConversationAndBoardCoordinator(
                                    connectionId = selectedProjection.installationId,
                                    store = store,
                                    transportProvider = {
                                        organisationCoordinator.transportForOrganisation(selectedProjection.installationId)
                                    },
                                    sseConnectorProvider = {
                                        organisationCoordinator.sseConnectorForOrganisation(selectedProjection.installationId)
                                    },
                                )
                            }
                            val desktopCoordinator = remember(selectedProjection.installationId) {
                                ReadOnlyDesktopSessionCoordinator(
                                    connectionId = selectedProjection.installationId,
                                    store = store,
                                    transportProvider = {
                                        organisationCoordinator.transportForOrganisation(selectedProjection.installationId)
                                    },
                                    streamOpenerProvider = {
                                        organisationCoordinator.desktopStreamOpenerForOrganisation(selectedProjection.installationId)
                                    },
                                )
                            }
                            val lightManagementCoordinator = remember(selectedProjection.installationId) {
                                LightManagementCoordinator(
                                    connectionId = selectedProjection.installationId,
                                    store = store,
                                    transportProvider = {
                                        organisationCoordinator.transportForOrganisation(selectedProjection.installationId)
                                    },
                                )
                            }
                            OrganisationInstallationPane(
                                projection = selectedProjection,
                                store = store,
                                coordinator = organisationCoordinator,
                                inboxCoordinator = inboxCoordinator,
                                conversationCoordinator = conversationCoordinator,
                                lightManagementCoordinator = lightManagementCoordinator,
                                desktopCoordinator = desktopCoordinator,
                                pushSyncCoordinator = pushSyncCoordinator,
                                routedOpenTarget = routedOpenTarget,
                                onConsumeRoutedOpenTarget = { routedOpenTarget = null },
                                onImmersiveConversationChanged = { isImmersiveConversationOpen = it },
                                onAccessRemoved = { orgName ->
                                    globalBannerMessage = "你在「$orgName」的访问权限已变更或设备已被移除，该组织的本地凭据与离线缓存已自动安全擦除。"
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    pendingOrganisationConfirmation?.let { pending ->
        OrganisationDiscoveryConfirmationDialog(
            serverUrl = pending.serverUrl,
            messageResourceId = pending.messageResourceId,
            onCancel = {
                externalOrganisationConfirmationGate.cancel(pending.serverUrl)
                if (pendingOrganisationConfirmation?.serverUrl == pending.serverUrl) {
                    pendingOrganisationConfirmation = null
                }
            },
            onContinue = { serverUrl ->
                val confirmedServerUrl = externalOrganisationConfirmationGate.continueToSignIn(serverUrl)
                if (pendingOrganisationConfirmation?.serverUrl == serverUrl) {
                    pendingOrganisationConfirmation = null
                }
                confirmedServerUrl?.let(openOrganisationOffer)
            },
        )
    }

    externalOrganisationErrorMessage?.let { messageResourceId ->
        AlertDialog(
            onDismissRequest = { externalOrganisationErrorMessage = null },
            text = { Text(stringResource(messageResourceId)) },
            confirmButton = {
                Button(onClick = { externalOrganisationErrorMessage = null }) {
                    Text(stringResource(R.string.pairing_cancel))
                }
            },
        )
    }

    pendingExplicitChallenge?.let { prompt ->
        var typedCode by remember(prompt.expectedCode) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = {
                prompt.deferred.completeExceptionally(StepUpCancelledException("User dismissed explicit challenge"))
            },
            title = { Text(prompt.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(prompt.subtitle, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "当前手机未开启系统锁屏，请输入下方两位防误触确认码（${prompt.expectedCode}）以放行高危操作：",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = typedCode,
                        onValueChange = { typedCode = it.take(2) },
                        singleLine = true,
                        label = { Text("输入 ${prompt.expectedCode}") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { prompt.deferred.complete(typedCode) },
                    enabled = typedCode.length == 2,
                ) {
                    Text("确认放行")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        prompt.deferred.completeExceptionally(StepUpCancelledException("User cancelled explicit challenge"))
                    },
                ) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
fun TopLevelInstallationSwitcherBar(
    projections: List<NeedsYouProjection>,
    activeInstallationId: String?,
    onSelectInstallation: (String) -> Unit,
) {
    if (projections.isEmpty()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (item in projections) {
            val isSelected = item.installationId == activeInstallationId
            val statusDot = when (item.presence) {
                InstallationPresence.OnlineDirect, InstallationPresence.OnlineRelay -> "●"
                is InstallationPresence.HostSleeping -> "◐"
                is InstallationPresence.Disconnected -> "○"
            }
            val kindTag = when (item.kind) {
                InstallationConnection.Kind.PERSONAL_MAC -> "Mac"
                InstallationConnection.Kind.ORGANISATION -> "组织"
            }
            FilterChip(
                selected = isSelected,
                onClick = { onSelectInstallation(item.installationId) },
                label = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("$statusDot ${item.displayName} ($kindTag)")
                        if (item.needsYouCount > 0) {
                            Badge {
                                Text(item.needsYouCount.toString())
                            }
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun WorkspaceBottomNavigationBar(
    selectedDestination: WorkspacePrimaryDestination,
    needsYouCount: Int,
    onSelectDestination: (WorkspacePrimaryDestination) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    NavigationBar {
        for (dest in WorkspacePrimaryDestination.entries) {
            NavigationBarItem(
                selected = selectedDestination == dest,
                onClick = {
                    if (selectedDestination != dest) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectDestination(dest)
                    }
                },
                icon = {
                    if (dest == WorkspacePrimaryDestination.NEEDS_YOU && needsYouCount > 0) {
                        BadgedBox(
                            badge = {
                                Badge {
                                    Text(needsYouCount.toString())
                                }
                            }
                        ) {
                            Text(dest.glyph)
                        }
                    } else {
                        Text(dest.glyph)
                    }
                },
                label = { Text(dest.label) },
            )
        }
    }
}

@Composable
private fun EmptyInstallationsPane(
    onStartPersonalPairing: (scan: Boolean) -> Unit,
    onStartOrganisationSignIn: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.pairing_signed_out), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.pairing_instructions),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp, bottom = 20.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onStartPersonalPairing(true) },
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.pairing_scan))
            }
            OutlinedButton(
                onClick = { onStartPersonalPairing(false) },
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.pairing_paste))
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedButton(
            onClick = onStartOrganisationSignIn,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.pairing_organisation))
        }
    }
}

@Composable
private fun OrganisationInstallationPane(
    projection: NeedsYouProjection,
    store: InstallationStore,
    coordinator: OrganisationSessionCoordinator,
    inboxCoordinator: NeedsYouInboxCoordinator,
    conversationCoordinator: ConversationAndBoardCoordinator,
    lightManagementCoordinator: LightManagementCoordinator,
    desktopCoordinator: ReadOnlyDesktopSessionCoordinator,
    pushSyncCoordinator: DevicePushSyncCoordinator?,
    routedOpenTarget: OpenDeepLinkTarget?,
    onConsumeRoutedOpenTarget: () -> Unit,
    onImmersiveConversationChanged: (Boolean) -> Unit,
    onAccessRemoved: (String) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val connectionId = projection.installationId

    var activeDest by rememberSaveable(connectionId) { mutableStateOf(WorkspacePrimaryDestination.CONVERSATIONS) }
    val destinationStateHolder = rememberSaveableStateHolder()
    val composerAttachmentDrafts = remember(connectionId) { ConversationComposerAttachmentDrafts(connectionId) }
    var runtimeSubMode by rememberSaveable(connectionId) { mutableStateOf(RuntimeSubMode.DESKTOP) }
    var highlightedInboxId by remember(connectionId) { mutableStateOf<String?>(null) }
    var selectedConversationId by rememberSaveable(connectionId) { mutableStateOf<String?>(null) }
    var requestedDeliverableId by remember(connectionId) { mutableStateOf<String?>(null) }
    var inboxItems by remember(connectionId) {
        mutableStateOf(inboxCoordinator.readCachedItems())
    }
    var conversationDirectoryRevision by remember(connectionId) { mutableIntStateOf(0) }
    var devices by remember(connectionId) { mutableStateOf<List<PairedDeviceSummary>>(emptyList()) }
    var syncError by remember(connectionId) { mutableStateOf<String?>(null) }

    val isHostReachable = projection.presence is InstallationPresence.OnlineDirect ||
        projection.presence is InstallationPresence.OnlineRelay ||
        projection.presence !is InstallationPresence.Disconnected

    // Notify parent shell when immersive secondary conversation view opens or closes
    LaunchedEffect(activeDest, selectedConversationId) {
        onImmersiveConversationChanged(
            activeDest == WorkspacePrimaryDestination.CONVERSATIONS && selectedConversationId != null
        )
    }

    // Haptics when a new Needs-You item arrives online
    var inboxHapticSnap by remember(connectionId) {
        mutableStateOf(HapticObservationSnapshot(inboxCount = inboxItems.size))
    }
    LaunchedEffect(inboxItems.size, isHostReachable) {
        val (nextSnap, moments) = ConversationHapticTriggerDetector.evaluate(
            previous = inboxHapticSnap,
            liveTurn = null,
            currentInboxCount = inboxItems.size,
            isHostReachable = isHostReachable,
        )
        inboxHapticSnap = nextSnap
        if (ConversationHapticMoment.INBOX_DECISION_ARRIVED in moments) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    LaunchedEffect(routedOpenTarget, connectionId) {
        val target = routedOpenTarget ?: return@LaunchedEffect
        val resolved = LumenBoxDeepLinkRouter.resolveTargetConnection(store, target)
        if (resolved?.id == connectionId) {
            when (target.preferredTab) {
                OpenDeepLinkTarget.FocusTab.NEEDS_YOU -> {
                    selectedConversationId = null
                    activeDest = WorkspacePrimaryDestination.NEEDS_YOU
                    highlightedInboxId = target.inboxId
                }
                OpenDeepLinkTarget.FocusTab.CONVERSATIONS -> {
                    activeDest = WorkspacePrimaryDestination.CONVERSATIONS
                    selectedConversationId = target.conversationId
                }
                OpenDeepLinkTarget.FocusTab.BOARD_DELIVERABLES -> {
                    selectedConversationId = null
                    activeDest = WorkspacePrimaryDestination.RUNTIME
                    runtimeSubMode = RuntimeSubMode.BOARD_DELIVERABLES
                }
            }
            onConsumeRoutedOpenTarget()
        }
    }

    suspend fun refreshAll() {
        syncError = null
        try {
            inboxCoordinator.flushPendingDecisions()
            lightManagementCoordinator.flushPendingConversationCreations()
            conversationCoordinator.flushPendingConversationsQueue()
            conversationCoordinator.syncDurableChanges()
            inboxItems = inboxCoordinator.refreshInbox()
            devices = coordinator.listDevices(connectionId)
            runCatching { pushSyncCoordinator?.syncConnectionPush(connectionId) }
        } catch (err: ApiEnvelopeException) {
            if (err.envelope.isAccessRemoved) {
                onAccessRemoved(projection.displayName)
                return
            }
            syncError = "同步失败（${err.envelope.code}）：${err.envelope.error}"
        } catch (err: Throwable) {
            syncError = err.message
        }
    }

    LaunchedEffect(connectionId) {
        refreshAll()
    }

    LaunchedEffect(connectionId) {
        runCatching {
            conversationCoordinator.collectOrganisationGlobalEventsStreamWithRecovery(
                onDurableEvent = { inboxItems = inboxCoordinator.readCachedItems() },
                onDurableCatchUp = { inboxItems = inboxCoordinator.readCachedItems() },
                onConversationDirectoryChanged = { conversationDirectoryRevision += 1 },
            )
        }.onFailure { err ->
            if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                onAccessRemoved(projection.displayName)
            }
        }
    }

    val inImmersiveChat = activeDest == WorkspacePrimaryDestination.CONVERSATIONS && selectedConversationId != null

    Column(modifier = Modifier.fillMaxSize()) {
        // Honest offline banner on non-chat tabs if unreachable
        if (!inImmersiveChat && !isHostReachable) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${projection.displayName} 当前连接不可达，显示本机加密缓存",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = { scope.launch { refreshAll() } }) {
                        Text("重试")
                    }
                }
            }
        }

        syncError?.takeIf { !inImmersiveChat }?.let { msg ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Text(
                    text = msg,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            when (activeDest) {
                WorkspacePrimaryDestination.CONVERSATIONS -> {
                    destinationStateHolder.SaveableStateProvider(
                        conversationComposerSaveableStateKey(connectionId, selectedConversationId),
                    ) {
                        ConversationsSection(
                            connectionId = connectionId,
                            isOnline = isHostReachable,
                            coordinator = conversationCoordinator,
                            lightManagementCoordinator = lightManagementCoordinator,
                            enableOrganisationStreamRecovery = true,
                            directoryRefreshRevision = conversationDirectoryRevision,
                            selectedConversationId = selectedConversationId,
                            onSelectConversationId = { selectedConversationId = it },
                            pendingQuestions = inboxItems.filterIsInstance<InboxDecisionItem.Question>(),
                            // INV-2761: the whole inbox, so a conversation's dock can answer what waits in it.
                            inboxItems = inboxItems,
                            inboxCoordinator = inboxCoordinator,
                            onInboxItemsChanged = { inboxItems = it },
                            composerAttachmentDrafts = composerAttachmentDrafts,
                            onOpenQuestionInbox = { itemId ->
                                highlightedInboxId = itemId
                                activeDest = WorkspacePrimaryDestination.NEEDS_YOU
                            },
                            onOpenDeliverableId = { delivId ->
                                selectedConversationId = null
                                requestedDeliverableId = delivId
                                runtimeSubMode = RuntimeSubMode.BOARD_DELIVERABLES
                                activeDest = WorkspacePrimaryDestination.RUNTIME
                            },
                            onAccessRemoved = { onAccessRemoved(projection.displayName) },
                            onReconnect = { scope.launch { refreshAll() } },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                WorkspacePrimaryDestination.NEEDS_YOU -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        NeedsYouInboxSection(
                            items = inboxItems,
                            isOnline = isHostReachable,
                            coordinator = inboxCoordinator,
                            highlightedInboxId = highlightedInboxId,
                            onClearHighlightedInboxId = { highlightedInboxId = null },
                            onItemsChanged = { inboxItems = it },
                            onAccessRemoved = { onAccessRemoved(projection.displayName) },
                        )
                    }
                }

                WorkspacePrimaryDestination.RUNTIME -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RuntimeModeSelectorRow(
                            selected = runtimeSubMode,
                            onSelect = { runtimeSubMode = it },
                        )
                        when (runtimeSubMode) {
                            RuntimeSubMode.DESKTOP -> {
                                ReadOnlyDesktopVncSection(
                                    connectionId = connectionId,
                                    isOnline = isHostReachable,
                                    coordinator = desktopCoordinator,
                                    onAccessRemoved = { onAccessRemoved(projection.displayName) },
                                )
                            }

                            RuntimeSubMode.BOARD_DELIVERABLES -> {
                                WorkBoardAndDeliverablesSection(
                                    connectionId = connectionId,
                                    isOnline = isHostReachable,
                                    coordinator = conversationCoordinator,
                                    requestedDeliverableId = requestedDeliverableId,
                                    onConsumeRequestedDeliverableId = { requestedDeliverableId = null },
                                    onJumpToConversation = { convId ->
                                        selectedConversationId = convId
                                        activeDest = WorkspacePrimaryDestination.CONVERSATIONS
                                    },
                                    onAccessRemoved = { onAccessRemoved(projection.displayName) },
                                )
                            }

                            RuntimeSubMode.ROUTINES -> {
                                RoutineLightManagementSection(
                                    connectionId = connectionId,
                                    isOnline = isHostReachable,
                                    coordinator = lightManagementCoordinator,
                                    onAccessRemoved = { onAccessRemoved(projection.displayName) },
                                )
                            }
                        }
                    }
                }

                WorkspacePrimaryDestination.SETTINGS -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(projection.displayName, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "HTTPS + 15m 内存令牌 · /changes 持久增量同步",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                OutlinedButton(onClick = { scope.launch { refreshAll() } }) {
                                    Text("同步")
                                }
                            }
                        }

                        PushPreferencesSectionCard(
                            connectionId = connectionId,
                            isOnline = isHostReachable,
                            store = store,
                            pushSyncCoordinator = pushSyncCoordinator,
                        )

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("我的登录设备 (/api/v1/devices)", style = MaterialTheme.typography.titleMedium)
                                if (devices.isEmpty()) {
                                    Text("暂无已登记设备记录。", style = MaterialTheme.typography.bodySmall)
                                } else {
                                    for (dev in devices) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                val selfTag = if (dev.isCurrentDevice) "（本机）" else ""
                                                Text("${dev.name}$selfTag", style = MaterialTheme.typography.bodyMedium)
                                                Text(
                                                    listOfNotNull(dev.platform, dev.lastSeenAt).joinToString(" · "),
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    scope.launch {
                                                        runCatching {
                                                            if (coordinator.revokeDevice(connectionId, dev.id) && !dev.isCurrentDevice) {
                                                                devices = coordinator.listDevices(connectionId)
                                                            }
                                                        }.onFailure { err ->
                                                            if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                                                                onAccessRemoved(projection.displayName)
                                                            }
                                                        }
                                                    }
                                                },
                                            ) {
                                                Text(if (dev.isCurrentDevice) "退出本机" else "吊销")
                                            }
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            coordinator.signOut(connectionId)
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("退出该组织并擦除本地加密缓存")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!inImmersiveChat) {
            WorkspaceBottomNavigationBar(
                selectedDestination = activeDest,
                needsYouCount = inboxItems.size,
                onSelectDestination = { activeDest = it },
            )
        }
    }
}

@Composable
private fun PersonalMacInstallationPane(
    installationId: String,
    installationName: String,
    store: InstallationStore,
    state: PersonalMacSessionState,
    inboxCoordinator: NeedsYouInboxCoordinator,
    conversationCoordinator: ConversationAndBoardCoordinator,
    lightManagementCoordinator: LightManagementCoordinator,
    desktopCoordinator: ReadOnlyDesktopSessionCoordinator,
    pushSyncCoordinator: DevicePushSyncCoordinator?,
    routedOpenTarget: OpenDeepLinkTarget?,
    onConsumeRoutedOpenTarget: () -> Unit,
    onImmersiveConversationChanged: (Boolean) -> Unit,
    pendingOfflineActions: Int,
    pairedDevices: List<PairedDeviceSummary>,
    onReconnect: () -> Unit,
    onRefreshDevices: () -> Unit,
    onRevokeDevice: (String) -> Unit,
    onUnpairMac: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    var confirmUnpair by remember(installationId) { mutableStateOf(false) }
    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text("解除与 $installationName 的配对？") },
            text = { Text("此操作会从本机删除该 Mac 的配对凭据、离线缓存和未同步操作。Mac 上的数据不会被删除。") },
            confirmButton = {
                Button(onClick = {
                    confirmUnpair = false
                    onUnpairMac()
                }) { Text("解除配对") }
            },
            dismissButton = {
                OutlinedButton(onClick = { confirmUnpair = false }) { Text("取消") }
            },
        )
    }
    var activeDest by rememberSaveable(installationId) { mutableStateOf(WorkspacePrimaryDestination.CONVERSATIONS) }
    val destinationStateHolder = rememberSaveableStateHolder()
    val composerAttachmentDrafts = remember(installationId) { ConversationComposerAttachmentDrafts(installationId) }
    var runtimeSubMode by rememberSaveable(installationId) { mutableStateOf(RuntimeSubMode.DESKTOP) }
    var highlightedInboxId by remember(installationId) { mutableStateOf<String?>(null) }
    var selectedConversationId by rememberSaveable(installationId) { mutableStateOf<String?>(null) }
    var requestedDeliverableId by remember(installationId) { mutableStateOf<String?>(null) }
    var inboxItems by remember(state) {
        mutableStateOf(inboxCoordinator.readCachedItems())
    }
    val isOnline = state is PersonalMacSessionState.Online

    LaunchedEffect(activeDest, selectedConversationId) {
        onImmersiveConversationChanged(
            activeDest == WorkspacePrimaryDestination.CONVERSATIONS && selectedConversationId != null
        )
    }

    var inboxHapticSnap by remember(installationId) {
        mutableStateOf(HapticObservationSnapshot(inboxCount = inboxItems.size))
    }
    LaunchedEffect(inboxItems.size, isOnline) {
        val (nextSnap, moments) = ConversationHapticTriggerDetector.evaluate(
            previous = inboxHapticSnap,
            liveTurn = null,
            currentInboxCount = inboxItems.size,
            isHostReachable = isOnline,
        )
        inboxHapticSnap = nextSnap
        if (ConversationHapticMoment.INBOX_DECISION_ARRIVED in moments) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    LaunchedEffect(routedOpenTarget, installationId) {
        val target = routedOpenTarget ?: return@LaunchedEffect
        val resolved = LumenBoxDeepLinkRouter.resolveTargetConnection(store, target)
        if (resolved?.id == installationId) {
            when (target.preferredTab) {
                OpenDeepLinkTarget.FocusTab.NEEDS_YOU -> {
                    selectedConversationId = null
                    activeDest = WorkspacePrimaryDestination.NEEDS_YOU
                    highlightedInboxId = target.inboxId
                }
                OpenDeepLinkTarget.FocusTab.CONVERSATIONS -> {
                    activeDest = WorkspacePrimaryDestination.CONVERSATIONS
                    selectedConversationId = target.conversationId
                }
                OpenDeepLinkTarget.FocusTab.BOARD_DELIVERABLES -> {
                    selectedConversationId = null
                    activeDest = WorkspacePrimaryDestination.RUNTIME
                    runtimeSubMode = RuntimeSubMode.BOARD_DELIVERABLES
                }
            }
            onConsumeRoutedOpenTarget()
        }
    }

    LaunchedEffect(isOnline) {
        if (isOnline) {
            runCatching {
                inboxCoordinator.flushPendingDecisions()
                lightManagementCoordinator.flushPendingConversationCreations()
                conversationCoordinator.flushPendingConversationsQueue()
                conversationCoordinator.syncDurableChanges()
                inboxItems = inboxCoordinator.refreshInbox()
                pushSyncCoordinator?.syncConnectionPush(installationId)
            }
            runCatching {
                conversationCoordinator.collectGlobalEventsStream {
                    inboxItems = inboxCoordinator.readCachedItems()
                }
            }
        }
    }

    val inImmersiveChat = activeDest == WorkspacePrimaryDestination.CONVERSATIONS && selectedConversationId != null

    Column(modifier = Modifier.fillMaxSize()) {
        // Honest host connectivity / sleep status strip outside full-screen chat
        if (!inImmersiveChat) {
            when (state) {
                is PersonalMacSessionState.HostSleeping -> {
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        HostSleepingBanner(
                            lastSeenAt = state.lastSeenAt,
                            reason = state.reason,
                            onRetryWakeConnect = onReconnect,
                        )
                    }
                }

                is PersonalMacSessionState.Disconnected -> {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${state.displayName} 当前离线", style = MaterialTheme.typography.labelLarge)
                                state.lastSeenAt?.let {
                                    Text("最后在线：$it", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            OutlinedButton(onClick = onReconnect) {
                                Text("重连")
                            }
                        }
                    }
                }

                is PersonalMacSessionState.Connecting -> {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "正在重连 ${state.displayName}（Noise_IK）…",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }

                is PersonalMacSessionState.Pairing -> {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "正在配对 ${state.displayName}…",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }

                is PersonalMacSessionState.Online,
                PersonalMacSessionState.Unpaired -> Unit
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            when (activeDest) {
                WorkspacePrimaryDestination.CONVERSATIONS -> {
                    destinationStateHolder.SaveableStateProvider(
                        conversationComposerSaveableStateKey(installationId, selectedConversationId),
                    ) {
                        ConversationsSection(
                            connectionId = installationId,
                            isOnline = isOnline,
                            coordinator = conversationCoordinator,
                            lightManagementCoordinator = lightManagementCoordinator,
                            selectedConversationId = selectedConversationId,
                            onSelectConversationId = { selectedConversationId = it },
                            pendingQuestions = inboxItems.filterIsInstance<InboxDecisionItem.Question>(),
                            // INV-2761: the whole inbox, so a conversation's dock can answer what waits in it.
                            inboxItems = inboxItems,
                            inboxCoordinator = inboxCoordinator,
                            onInboxItemsChanged = { inboxItems = it },
                            composerAttachmentDrafts = composerAttachmentDrafts,
                            onOpenQuestionInbox = { itemId ->
                                highlightedInboxId = itemId
                                activeDest = WorkspacePrimaryDestination.NEEDS_YOU
                            },
                            onReconnect = onReconnect,
                            onOpenDeliverableId = { delivId ->
                                selectedConversationId = null
                                requestedDeliverableId = delivId
                                runtimeSubMode = RuntimeSubMode.BOARD_DELIVERABLES
                                activeDest = WorkspacePrimaryDestination.RUNTIME
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                WorkspacePrimaryDestination.NEEDS_YOU -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        NeedsYouInboxSection(
                            items = inboxItems,
                            isOnline = isOnline,
                            pendingOfflineActions = pendingOfflineActions,
                            coordinator = inboxCoordinator,
                            highlightedInboxId = highlightedInboxId,
                            onClearHighlightedInboxId = { highlightedInboxId = null },
                            onItemsChanged = { inboxItems = it },
                        )
                    }
                }

                WorkspacePrimaryDestination.RUNTIME -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RuntimeModeSelectorRow(
                            selected = runtimeSubMode,
                            onSelect = { runtimeSubMode = it },
                        )
                        when (runtimeSubMode) {
                            RuntimeSubMode.DESKTOP -> {
                                ReadOnlyDesktopVncSection(
                                    connectionId = installationId,
                                    isOnline = isOnline,
                                    coordinator = desktopCoordinator,
                                )
                            }

                            RuntimeSubMode.BOARD_DELIVERABLES -> {
                                WorkBoardAndDeliverablesSection(
                                    connectionId = installationId,
                                    isOnline = isOnline,
                                    coordinator = conversationCoordinator,
                                    requestedDeliverableId = requestedDeliverableId,
                                    onConsumeRequestedDeliverableId = { requestedDeliverableId = null },
                                    onJumpToConversation = { convId ->
                                        selectedConversationId = convId
                                        activeDest = WorkspacePrimaryDestination.CONVERSATIONS
                                    },
                                )
                            }

                            RuntimeSubMode.ROUTINES -> {
                                RoutineLightManagementSection(
                                    connectionId = installationId,
                                    isOnline = isOnline,
                                    coordinator = lightManagementCoordinator,
                                )
                            }
                        }
                    }
                }

                WorkspacePrimaryDestination.SETTINGS -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (state is PersonalMacSessionState.Online) {
                            val pathLabel = when (state.mode) {
                                TransportPathMode.DIRECT -> "局域网 / Tailnet 直连 (Noise_IK)"
                                TransportPathMode.RELAY -> "端到端加密中继 (Noise_IK)"
                            }
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text("${state.displayName} 已在线", style = MaterialTheme.typography.titleMedium)
                                    Text("加密传输路径：$pathLabel", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = { confirmUnpair = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("解除本机与该个人 Mac 的配对并擦除本地缓存")
                        }

                        PushPreferencesSectionCard(
                            connectionId = installationId,
                            isOnline = isOnline,
                            store = store,
                            pushSyncCoordinator = pushSyncCoordinator,
                        )

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("已配对设备", style = MaterialTheme.typography.titleMedium)
                                    OutlinedButton(onClick = onRefreshDevices) {
                                        Text("刷新")
                                    }
                                }
                                for (device in pairedDevices) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            val suffix = if (device.isCurrentDevice) "（本机）" else ""
                                            Text("${device.name}$suffix", style = MaterialTheme.typography.bodyMedium)
                                            Text(
                                                listOfNotNull(device.platform, device.lastSeenAt).joinToString(" · "),
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                        }
                                        if (!device.isCurrentDevice && isOnline) {
                                            OutlinedButton(onClick = { onRevokeDevice(device.id) }) {
                                                Text("移除")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!inImmersiveChat) {
            WorkspaceBottomNavigationBar(
                selectedDestination = activeDest,
                needsYouCount = inboxItems.size,
                onSelectDestination = { activeDest = it },
            )
        }
    }
}

@Composable
private fun RuntimeModeSelectorRow(
    selected: RuntimeSubMode,
    onSelect: (RuntimeSubMode) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (mode in RuntimeSubMode.entries) {
            FilterChip(
                selected = selected == mode,
                onClick = { onSelect(mode) },
                label = { Text(mode.label) },
            )
        }
    }
}

@Composable
fun HostSleepingBanner(
    lastSeenAt: String,
    reason: String,
    onRetryWakeConnect: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Mac 已休眠（最后在线时间：$lastSeenAt）",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            Text(
                text = "已收到宿主机休眠通知（$reason），当前正在浏览本机 256-bit 加密离线缓存；Mac 唤醒后将通过 Noise_IK 自动恢复同步。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            OutlinedButton(onClick = onRetryWakeConnect) {
                Text("检查是否已唤醒")
            }
        }
    }
}
