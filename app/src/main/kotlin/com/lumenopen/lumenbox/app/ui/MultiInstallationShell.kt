package com.lumenopen.lumenbox.app.ui

import androidx.compose.runtime.DisposableEffect
import com.lumenopen.lumenbox.app.health.FirstReply
import com.lumenopen.lumenbox.app.health.End
import com.lumenopen.lumenbox.app.health.journeyEnd
import com.lumenopen.lumenbox.app.health.loginJourney
import android.os.Build
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.AppPushProvider
import com.lumenopen.lumenbox.app.LumenBoxMessagingBridge
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.SessionRuntime
import com.lumenopen.lumenbox.app.reconnectPairedPushTransport
import com.lumenopen.lumenbox.app.security.ExplicitChallengeUiDialog
import com.lumenopen.lumenbox.app.security.MeAppLockController
import com.lumenopen.lumenbox.app.security.StepUpBiometricGateway
import com.lumenopen.lumenbox.app.words.failureText
import com.lumenopen.lumenbox.auth.OAuthExchangeOutcome
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.conversation.ConversationHapticMoment
import com.lumenopen.lumenbox.conversation.ConversationHapticTriggerDetector
import com.lumenopen.lumenbox.conversation.HapticObservationSnapshot
import com.lumenopen.lumenbox.conversation.WorkItemSummary
import com.lumenopen.lumenbox.desktop.DesktopBinaryStreamOpener
import com.lumenopen.lumenbox.desktop.ReadOnlyDesktopSessionCoordinator
import com.lumenopen.lumenbox.inbox.InboxLanding
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.ReconnectedInbox
import com.lumenopen.lumenbox.inbox.NeedsYouOrdering
import com.lumenopen.lumenbox.inbox.StepUpChallengeAuthenticator
import com.lumenopen.lumenbox.me.ConnectionFailure
import com.lumenopen.lumenbox.me.ConnectionStatuses
import com.lumenopen.lumenbox.pairing.OrganisationDiscoveryConfirmationGate
import com.lumenopen.lumenbox.pairing.PairingQrDecoder
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import com.lumenopen.lumenbox.push.DevicePushSyncCoordinator
import com.lumenopen.lumenbox.push.LumenBoxDeepLinkRouter
import com.lumenopen.lumenbox.push.OpenDeepLinkTarget
import com.lumenopen.lumenbox.push.fetchWakeNotification
import com.lumenopen.lumenbox.relay.TransportPathMode
import com.lumenopen.lumenbox.roster.BoxRowOpen
import com.lumenopen.lumenbox.roster.ConversationSelection
import com.lumenopen.lumenbox.roster.ConversationSelectionRules
import com.lumenopen.lumenbox.roster.ConversationReadMarkers
import com.lumenopen.lumenbox.roster.InstallationNeedsYou
import com.lumenopen.lumenbox.roster.NeedsYouEntry
import com.lumenopen.lumenbox.roster.OthersInboxRead
import com.lumenopen.lumenbox.roster.NeedsYouTotals
import com.lumenopen.lumenbox.roster.Roster
import com.lumenopen.lumenbox.roster.RosterInput
import com.lumenopen.lumenbox.roster.RosterRow
import com.lumenopen.lumenbox.security.StepUpCancelledException
import com.lumenopen.lumenbox.security.StepUpSecurityPolicy
import com.lumenopen.lumenbox.session.OrganisationOnboardingState
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.session.handlePendingOAuthCallback
import com.lumenopen.lumenbox.session.PairedDeviceSummary
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationPresence
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.storage.NeedsYouProjection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private sealed interface ActiveModal {
    data object None : ActiveModal
    data object PairPersonalMac : ActiveModal
    class AddOrganisation(val offer: QrScanOutcome.Organisation? = null) : ActiveModal
}

/**
 * The shell's bottom navigation tabs, as the Mac and the iPhone name them (`INV-2764`, three since
 * `INV-2760`):
 * 1. `CONVERSATIONS` ("对话/Conversations") — the landing tab: the agent roster, the conversation
 *    directory behind it, an open conversation, and the live desktop watching over all of them.
 * 2. `MATTERS` ("事/Matters") — three segments: 需要你 · 任务 · 自动化, with the needs-you badge.
 * 3. `ME` ("我/Me").
 */
enum class WorkspacePrimaryDestination(@StringRes val label: Int, val glyph: String) {
    CONVERSATIONS(R.string.shell_tab_conversations, "💬"),
    MATTERS(R.string.shell_tab_matters, "🖥"),
    ME(R.string.shell_tab_me, "⚙"),
}

/** The three segments of the matters tab (`INV-2760`); the order is the order they stand in. */
internal enum class MattersSegment(@StringRes val label: Int, val tag: String) {
    NEEDS_YOU(R.string.shell_segment_needs_you, "needs-you"),
    BOARD_DELIVERABLES(R.string.shell_segment_tasks, "tasks"),
    ROUTINES(R.string.shell_segment_automations, "automations"),
}

/**
 * What genuinely differs between the installation kinds inside the one [InstallationPane]
 * (`INV-2760`): the state the honest banners read, the devices the Me tab lists, who reconnects,
 * and who is told when access is removed. The tabs, the segments, the deep-link routing and the
 * bottom bar are written once for both kinds.
 */
sealed interface InstallationContext {
    /** Whether the installation can be reached now: what the banners and the reads gate on. */
    val online: Boolean

    /**
     * What the pane's cached reading is remembered against. A personal Mac's reading moves as its
     * session moves; an organisation's belongs to the connection alone.
     */
    val cacheKey: Any?

    /** A personal Mac: its session state drives the banners, and the shell drives the reconnect. */
    data class PersonalMac(
        val state: PersonalMacSessionState,
        val pendingOfflineActions: Int,
        val pairedDevices: List<PairedDeviceSummary>,
        val onReconnect: () -> Unit,
        val onRefreshDevices: () -> Unit,
        val onRevokeDevice: (String) -> Unit,
        val onUnpairMac: () -> Unit,
        val notificationTransport: (suspend (InstallationConnection) -> ApiTransport?)? = null,
    ) : InstallationContext {
        override val online: Boolean get() = state is PersonalMacSessionState.Online
        override val cacheKey: Any get() = state
    }

    /** An organisation: the projection carries its presence, and access can be removed. */
    data class Organisation(
        val projection: NeedsYouProjection,
        val coordinator: OrganisationSessionCoordinator,
        val onAccessRemoved: (String) -> Unit,
    ) : InstallationContext {
        override val online: Boolean
            get() = projection.presence is InstallationPresence.OnlineDirect ||
                projection.presence is InstallationPresence.OnlineRelay ||
                projection.presence !is InstallationPresence.Disconnected
        override val cacheKey: Any? get() = null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MultiInstallationShell(
    store: InstallationStore,
    runtime: SessionRuntime,
    organisationCoordinator: OrganisationSessionCoordinator,
    pushSyncCoordinator: DevicePushSyncCoordinator? = null,
    stepUpGateway: StepUpBiometricGateway? = null,
    // The 「我」 tab's appearance and app lock, held by the activity (INV-2763).
    appearanceState: MeAppearanceState? = null,
    appLock: MeAppLockController? = null,
    pendingDeepLinkPairUri: String?,
    onConsumeDeepLinkPairUri: () -> Unit,
    onPairOfferHandled: (String) -> Unit = {},
    pendingOAuthCallbackUri: String?,
    onConsumeOAuthCallbackUri: () -> Unit,
    pendingOpenDeepLinkTarget: OpenDeepLinkTarget? = null,
    onConsumeOpenDeepLinkTarget: () -> Unit = {},
    pendingExternalOrganisationUri: String? = null,
    onConsumeExternalOrganisationUri: () -> Unit = {},
) {
    val context = LocalContext.current
    val login = loginJourney()
    val decisionLanguageTag by rememberUpdatedState(LocalConfiguration.current.locales[0].toLanguageTag())
    val projections by store.projections.collectAsState()
    val activeId by store.activeInstallationId.collectAsState()
    val orgOnboardingState by organisationCoordinator.onboardingState.collectAsState()
    val scope = rememberCoroutineScope()

    var activeModal by remember { mutableStateOf<ActiveModal>(ActiveModal.None) }
    var pairInitialUri by remember { mutableStateOf<String?>(null) }
    var startPairingWithCamera by remember { mutableStateOf(false) }
    var pairingBusy by remember { mutableStateOf(false) }
    var pairingError by remember { mutableStateOf<String?>(null) }
    val openOrganisationOffer: (QrScanOutcome.Organisation) -> Unit = { offer ->
        if (orgOnboardingState !is OrganisationOnboardingState.ExchangingCode) {
            organisationCoordinator.resetOnboarding()
        }
        activeModal = ActiveModal.AddOrganisation(offer)
    }
    var pendingOrganisationConfirmation by remember {
        mutableStateOf<QrScanOutcome.Organisation?>(null)
    }
    // The link that asked, so that a recreated activity does not ask again for a code already answered.
    var pendingOrganisationLink by remember { mutableStateOf<String?>(null) }
    var externalOrganisationErrorMessage by remember { mutableStateOf<Int?>(null) }
    val externalOrganisationConfirmationGate = remember { OrganisationDiscoveryConfirmationGate() }
    fun requestOrganisationDestinationConfirmation(offer: QrScanOutcome.Organisation, link: String) {
        login?.begin()
        externalOrganisationErrorMessage = null
        externalOrganisationConfirmationGate.offer(offer.scanKey)
        pendingOrganisationConfirmation = offer
        pendingOrganisationLink = link
    }
    fun rejectExternalOrganisationLink(messageResourceId: Int) {
        pendingOrganisationConfirmation?.let { externalOrganisationConfirmationGate.cancel(it.scanKey) }
        pendingOrganisationConfirmation = null
        pendingOrganisationLink = null
        login?.begin()
        login?.finish(End.INVALID)
        externalOrganisationErrorMessage = messageResourceId
    }
    fun closeOrganisationConfirmation(offer: QrScanOutcome.Organisation) {
        if (pendingOrganisationConfirmation?.scanKey != offer.scanKey) return
        pendingOrganisationLink?.let(onPairOfferHandled)
        pendingOrganisationConfirmation = null
        pendingOrganisationLink = null
    }
    fun openPersonalPairing(uri: String) {
        pairInitialUri = uri
        startPairingWithCamera = false
        pairingError = null
        activeModal = ActiveModal.PairPersonalMac
    }
    var globalBannerMessage by remember { mutableStateOf<String?>(null) }
    val deepLinkNotSignedInBanner = stringResource(R.string.shell_banner_deep_link_not_signed_in)
    var routedOpenTarget by remember { mutableStateOf<OpenDeepLinkTarget?>(null) }
    // A row of the needs-you box the person tapped (INV-2760), carried to the pane of the installation it waits on.
    var boxRowOpen by remember { mutableStateOf<BoxRowOpen?>(null) }
    var pendingMacRemoval by remember { mutableStateOf<InstallationConnection?>(null) }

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

    val organisationStepUpAuthenticatorFor: (String) -> StepUpChallengeAuthenticator? = remember(stepUpGateway, context, organisationCoordinator) {
        { connectionId ->
            stepUpGateway?.let { gw ->
                StepUpChallengeAuthenticator { challenge, _ ->
                    gw.signWithStepUp(
                        context = context,
                        title = context.getString(R.string.step_up_prompt_title),
                        subtitle = context.getString(R.string.step_up_prompt_subtitle),
                        challenge = challenge,
                        policy = StepUpSecurityPolicy.ORGANISATION_DEFAULT,
                        explicitDialog = explicitChallengeDialog,
                        registeredKeyId = organisationCoordinator.registeredStepUpKeyId(connectionId),
                    )
                }
            }
        }
    }

    val defaultDeviceName = remember {
        listOfNotNull(Build.MANUFACTURER?.takeIf { it.isNotBlank() }, Build.MODEL?.takeIf { it.isNotBlank() })
            .joinToString(" ")
            .ifBlank { "Android Phone" }
    }

    val selectedProjection = projections.firstOrNull { it.installationId == activeId }
        ?: projections.firstOrNull()
    var isImmersiveConversationOpen by remember(selectedProjection?.installationId) { mutableStateOf(false) }
    var showingMe by remember(selectedProjection?.installationId) { mutableStateOf(false) }
    var openMeFor by rememberSaveable { mutableStateOf<String?>(null) }
    fun switchInstallation(id: String, keepMe: Boolean = false) {
        openMeFor = id.takeIf { keepMe && it != activeId }
        store.selectActiveInstallation(id)
    }

    val workspaceStates = rememberSaveableStateHolder()
    val workspaceDrafts = remember { mutableMapOf<String, ConversationComposerAttachmentDrafts>() }
    val installationIds = projections.map { it.installationId }.toSet()
    var previousInstallationIds by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    LaunchedEffect(installationIds) {
        for (removed in previousInstallationIds - installationIds) {
            workspaceStates.removeState(removed)
            workspaceDrafts.remove(removed)
        }
        previousInstallationIds = ArrayList(installationIds)
    }

    fun unpairLocalMac(installation: InstallationConnection) {
        if (store.findById(installation.id)?.connId != installation.connId) return
        runtime.unpairPersonalMac(installation.id)
        if (AppPushProvider.personalWakeSupported) {
            LumenBoxMessagingBridge.cancelConnectionNotifications(context, installation.connId)
        }
    }

    // The box adds every installation's share up from its own read (INV-2760): while the app is
    // open, each installation's inbox is fetched whenever the one shown is — not only the one
    // shown. Best effort: an installation this phone cannot reach keeps what its cache has and
    // is named under the box instead of counted.
    var othersInboxRevision by remember { mutableIntStateOf(0) }
    var othersUnreachable by remember { mutableStateOf<Set<String>>(emptySet()) }
    var othersRefreshFailed by remember { mutableStateOf<Set<String>>(emptySet()) }
    var offlineStoreRetry by remember { mutableIntStateOf(0) }
    val offlineStoreReady = remember(selectedProjection?.installationId, offlineStoreRetry) {
        selectedProjection?.let { canOpenOfflineData(store, it.installationId) } ?: true
    }
    // Bumped once a round of reads is done, so the totals below read the caches the round refilled.
    var othersCacheRevision by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(
        projections.map { it.installationId to it.presence::class },
        activeId,
        othersInboxRevision,
    ) {
        // Nothing tells this phone when something starts to wait on an installation it is not
        // showing, so while the app is on screen the others are read again and again.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            readOthersWhileShown(others = projections.any { it.installationId != activeId }) {
                // What the round finds of the installations it reads; the active one's inbox is read by
                // its own pane, which says of it itself.
                val failed = refreshOtherInstallationInboxes(projections, activeId) { projection ->
                    val id = projection.installationId
                    val transport = when (projection.kind) {
                        InstallationConnection.Kind.PERSONAL_MAC ->
                            store.findById(projection.installationId)?.let { connection ->
                                runtime.personal(connection.id).activeApiTransport(connection.connId)
                            }
                        InstallationConnection.Kind.ORGANISATION -> organisationCoordinator.transportForOrganisation(id)
                    }
                    if (transport == null) false else {
                        NeedsYouInboxCoordinator(connectionId = id, store = store, transportProvider = { transport }).refreshInbox()
                        true
                    }
                }
                // A round that was cancelled while it read says nothing. What it publishes is what it
                // found, and for the active installation what its own pane says now: a read of its own
                // that did not get through while this round read the others is not overwritten.
                coroutineContext.ensureActive()
                othersUnreachable = OthersInboxRead.published(failed, othersUnreachable, activeId)
                othersRefreshFailed = failed
                othersCacheRevision += 1
            }
        }
    }

    LaunchedEffect(pendingDeepLinkPairUri) {
        val uri = pendingDeepLinkPairUri ?: return@LaunchedEffect
        when (val outcome = PairingQrDecoder.evaluateDecodedText(uri)) {
            is QrScanOutcome.Organisation -> requestOrganisationDestinationConfirmation(outcome, uri)
            is QrScanOutcome.RejectedOffer -> {
                if (outcome.code.startsWith("invalid_organisation_")) {
                    rejectExternalOrganisationLink(scanProblem(outcome.code, R.string.organisation_external_link_invalid))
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
            is QrScanOutcome.Organisation -> requestOrganisationDestinationConfirmation(outcome, uri)
            is QrScanOutcome.RejectedOffer -> rejectExternalOrganisationLink(scanProblem(outcome.code, R.string.organisation_external_link_invalid))
            else -> rejectExternalOrganisationLink(R.string.organisation_external_link_invalid)
        }
        onConsumeExternalOrganisationUri()
    }

    LaunchedEffect(pendingOAuthCallbackUri) {
        val callbackUri = pendingOAuthCallbackUri
        if (!callbackUri.isNullOrBlank()) {
            if (activeModal !is ActiveModal.AddOrganisation) activeModal = ActiveModal.AddOrganisation()
            val attempt = login?.current
            handlePendingOAuthCallback(
                callbackUri = callbackUri,
                onConsumed = onConsumeOAuthCallbackUri,
            ) { pendingCallbackUri ->
                organisationCoordinator.handleOAuthCallback(
                    callbackUriString = pendingCallbackUri,
                    deviceName = defaultDeviceName,
                )
            }.onFailure { login?.finish(it.journeyEnd(), attempt) }.onSuccess { outcome ->
                if (outcome is OAuthExchangeOutcome.Authenticated) {
                    login?.finish(End.SUCCESS, attempt)
                    activeModal = ActiveModal.None
                } else {
                    login?.finish(End.AUTH, attempt)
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
            switchInstallation(matched.id)
            routedOpenTarget = openTarget
        } else {
            globalBannerMessage = deepLinkNotSignedInBanner
        }
    }

    Scaffold(
        topBar = {
            if (activeModal != ActiveModal.None || (selectedProjection != null && !isImmersiveConversationOpen)) {
                TopAppBar(
                    title = { Text(stringResource(R.string.app_name)) },
                    actions = {
                        if (activeModal == ActiveModal.None && selectedProjection != null) {
                            val openOrganisation = {
                                organisationCoordinator.resetOnboarding()
                                activeModal = ActiveModal.AddOrganisation()
                            }
                            var addMenuOpen by remember { mutableStateOf(false) }
                            Box(modifier = Modifier.padding(end = 8.dp)) {
                                OutlinedButton(onClick = { addMenuOpen = true }) {
                                    Text(stringResource(R.string.pairing_add_installation))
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
                                        text = { Text(stringResource(R.string.me_add_organisation)) },
                                        onClick = {
                                            addMenuOpen = false
                                            openOrganisation()
                                        },
                                    )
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
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
        ) {
            when (val modal = activeModal) {
                ActiveModal.PairPersonalMac -> {
                    CameraQrPairingScreen(
                        initialPairingUri = pairInitialUri,
                        startWithCamera = startPairingWithCamera,
                        pairedMacName = { runtime.pairedMac(it)?.displayName },
                        existingMacNames = projections.filter { it.kind == InstallationConnection.Kind.PERSONAL_MAC }
                            .mapTo(mutableSetOf()) { it.displayName },
                        isBusy = pairingBusy,
                        externalError = pairingError,
                        onPairRequested = { qrUri, macName, devName ->
                            val attempt = login?.begin()
                            pairingBusy = true
                            pairingError = null
                            scope.launch {
                                try {
                                    val signedIn = runtime.pairPersonalMac(qrUri, macName, devName)
                                    login?.finish(if (signedIn) End.SUCCESS else End.AUTH, attempt)
                                    onPairOfferHandled(qrUri)
                                    activeModal = ActiveModal.None
                                    pairInitialUri = null
                                } catch (err: kotlinx.coroutines.CancellationException) {
                                    login?.finish(End.CANCELLED, attempt)
                                    throw err
                                } catch (err: Exception) {
                                    login?.finish(err.journeyEnd(), attempt)
                                    Log.w("PersonalPairing", "pairAndConnect: " + failureName(err))
                                    pairingError = context.getString(R.string.pairing_failed)
                                } finally {
                                    pairingBusy = false
                                }
                            }
                        },
                        onCancel = {
                            login?.finish(End.CANCELLED)
                            pairInitialUri?.let(onPairOfferHandled)
                            activeModal = ActiveModal.None
                            pairInitialUri = null
                            pairingError = null
                        },
                        onOrganisationConfirmed = openOrganisationOffer,
                        onEnterOrganisationAddress = {
                            organisationCoordinator.resetOnboarding()
                            activeModal = ActiveModal.AddOrganisation()
                        },
                    )
                }

                is ActiveModal.AddOrganisation -> {
                    key(modal) {
                        OrganisationSignInScreen(
                            state = orgOnboardingState,
                            coordinator = organisationCoordinator,
                            onClose = {
                                login?.finish(End.CANCELLED)
                                activeModal = ActiveModal.None
                            },
                            initialServerUrl = modal.offer?.serverUrl,
                            confirmedCode = modal.offer as? QrScanOutcome.OrganisationOffer,
                            deviceName = defaultDeviceName,
                            onSignedIn = { activeModal = ActiveModal.None },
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
                                        Text(stringResource(R.string.shell_close))
                                    }
                                }
                            }
                        }

                        if (projections.size > 1) {
                            TopLevelInstallationSwitcherBar(
                                projections = projections,
                                activeInstallationId = activeId,
                                onSelectInstallation = { id -> switchInstallation(id, keepMe = showingMe) },
                                unavailableCounts = othersRefreshFailed,
                            )
                            HorizontalDivider()
                        }
                        val failedOthers = projections.filter {
                            it.installationId in othersRefreshFailed && it.installationId != selectedProjection?.installationId
                        }
                        if (!isImmersiveConversationOpen && failedOthers.isNotEmpty()) {
                            InstallationReadFailure(
                                stringResource(R.string.shell_other_inboxes_failed, failedOthers.joinToString(" · ") { it.displayName }),
                                onRetry = { othersInboxRevision += 1 },
                            )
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
                        } else if (!offlineStoreReady) {
                            InstallationReadFailure(
                                stringResource(R.string.shell_offline_store_failed, selectedProjection.displayName),
                                recoveryAction = {
                                    OfflineInstallationRemoval(selectedProjection) {
                                        when (selectedProjection.kind) {
                                            InstallationConnection.Kind.PERSONAL_MAC ->
                                                store.findById(selectedProjection.installationId)?.let(::unpairLocalMac)
                                            InstallationConnection.Kind.ORGANISATION -> scope.launch {
                                                organisationCoordinator.signOut(selectedProjection.installationId)
                                            }
                                        }
                                    }
                                },
                                onRetry = { offlineStoreRetry += 1 },
                            )
                        } else {
                            val id = selectedProjection.installationId
                            val personalCoordinator = if (selectedProjection.kind == InstallationConnection.Kind.PERSONAL_MAC) {
                                remember(runtime, id) { runtime.personal(id) }
                            } else null
                            val personalStepUpAuthenticator = remember(stepUpGateway, context, personalCoordinator) {
                                if (stepUpGateway == null || personalCoordinator == null) null else {
                                    StepUpChallengeAuthenticator { challenge, _ ->
                                        stepUpGateway.signWithStepUp(
                                            context = context,
                                            title = context.getString(R.string.step_up_prompt_title),
                                            subtitle = context.getString(R.string.step_up_prompt_subtitle),
                                            challenge = challenge,
                                            policy = StepUpSecurityPolicy.PERSONAL_DEFAULT,
                                            explicitDialog = explicitChallengeDialog,
                                            registeredKeyId = personalCoordinator.registeredStepUpKeyId(),
                                        )
                                    }
                                }
                            }
                            val installation: InstallationContext = when (selectedProjection.kind) {
                                InstallationConnection.Kind.PERSONAL_MAC -> {
                                    val coordinator = checkNotNull(personalCoordinator)
                                    val personalState by coordinator.state.collectAsState()
                                    var pairedDevices by remember(coordinator) { mutableStateOf<List<PairedDeviceSummary>>(emptyList()) }
                                    LaunchedEffect(coordinator, personalState) {
                                        pairedDevices = runCatching { coordinator.refreshPairedDevices() }.getOrDefault(emptyList())
                                    }
                                    InstallationContext.PersonalMac(
                                        state = personalState,
                                        pendingOfflineActions = coordinator.pendingOfflineActionCount(),
                                        notificationTransport = if (AppPushProvider.personalWakeSupported) {
                                            { connection -> coordinator.reconnectPairedPushTransport(connection, store) }
                                        } else null,
                                        pairedDevices = pairedDevices,
                                        onReconnect = {
                                            scope.launch {
                                                runCatching { coordinator.reconnect() }
                                            }
                                        },
                                        onRefreshDevices = {
                                            scope.launch {
                                                pairedDevices = runCatching { coordinator.refreshPairedDevices() }
                                                    .getOrDefault(pairedDevices)
                                            }
                                        },
                                        onRevokeDevice = { deviceId ->
                                            scope.launch {
                                                if (runCatching { coordinator.revokePairedDevice(deviceId) }.getOrDefault(false)) {
                                                    pairedDevices = runCatching { coordinator.refreshPairedDevices() }
                                                        .getOrDefault(emptyList())
                                                }
                                            }
                                        },
                                        onUnpairMac = { store.findById(id)?.let(::unpairLocalMac) },
                                    )
                                }
                                InstallationConnection.Kind.ORGANISATION -> InstallationContext.Organisation(
                                    projection = selectedProjection,
                                    coordinator = organisationCoordinator,
                                    onAccessRemoved = { orgName ->
                                        globalBannerMessage =
                                            context.getString(R.string.shell_banner_access_removed, orgName)
                                    },
                                )
                            }

                            val inboxCoordinator = when (installation) {
                                is InstallationContext.PersonalMac -> remember(selectedProjection.installationId, personalStepUpAuthenticator) {
                                    NeedsYouInboxCoordinator(
                                        connectionId = selectedProjection.installationId,
                                        store = store,
                                        transportProvider = { personalCoordinator?.activeApiTransport() },
                                        stepUpAuthenticator = personalStepUpAuthenticator,
                                        deviceIdProvider = { store.findById(selectedProjection.installationId)?.personalMetadata?.deviceId },
                                        decisionLanguageTag = { decisionLanguageTag },
                                    )
                                }
                                is InstallationContext.Organisation -> {
                                    val id = selectedProjection.installationId
                                    val sessionId by remember(store, id) {
                                        store.observeOrganisationSession(id)
                                    }.collectAsState(initial = store.findById(id)?.connId)
                                    val boundSessionId = sessionId
                                    remember(id, boundSessionId, organisationStepUpAuthenticatorFor) {
                                        NeedsYouInboxCoordinator(
                                            connectionId = id,
                                            store = store,
                                            transportProvider = {
                                                boundSessionId?.let { organisationCoordinator.transportForOrganisation(id, it) }
                                            },
                                            stepUpAuthenticator = organisationStepUpAuthenticatorFor(id),
                                            organisationSessionId = boundSessionId,
                                            decisionLanguageTag = { decisionLanguageTag },
                                        )
                                    }
                                }
                            }
                            val conversationCoordinator = when (installation) {
                                is InstallationContext.PersonalMac -> remember(selectedProjection.installationId) {
                                    ConversationAndBoardCoordinator(
                                        connectionId = selectedProjection.installationId,
                                        languageTag = { decisionLanguageTag },
                                        store = store,
                                        transportProvider = { personalCoordinator?.activeApiTransport() },
                                        sseConnectorProvider = {
                                            personalCoordinator?.activeRelayMux()?.let { personalCoordinator.sseConnector() }
                                        },
                                    )
                                }
                                is InstallationContext.Organisation -> remember(selectedProjection.installationId) {
                                    ConversationAndBoardCoordinator(
                                        connectionId = selectedProjection.installationId,
                                        languageTag = { decisionLanguageTag },
                                        store = store,
                                        transportProvider = {
                                            organisationCoordinator.transportForOrganisation(selectedProjection.installationId)
                                        },
                                        sseConnectorProvider = {
                                            organisationCoordinator.sseConnectorForOrganisation(selectedProjection.installationId)
                                        },
                                    )
                                }
                            }
                            val desktopCoordinator = when (installation) {
                                is InstallationContext.PersonalMac -> remember(selectedProjection.installationId) {
                                    ReadOnlyDesktopSessionCoordinator(
                                        connectionId = selectedProjection.installationId,
                                        store = store,
                                        transportProvider = { personalCoordinator?.activeApiTransport() },
                                        streamOpenerProvider = {
                                            personalCoordinator?.activeRelayMux()?.let {
                                                DesktopBinaryStreamOpener.overRelayMux(
                                                    muxProvider = { personalCoordinator.activeRelayMux() },
                                                )
                                            }
                                        },
                                    )
                                }
                                is InstallationContext.Organisation -> remember(selectedProjection.installationId) {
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
                            }
                            val lightManagementCoordinator = when (installation) {
                                is InstallationContext.PersonalMac -> remember(selectedProjection.installationId) {
                                    LightManagementCoordinator(
                                        connectionId = selectedProjection.installationId,
                                        store = store,
                                        transportProvider = { personalCoordinator?.activeApiTransport() },
                                    )
                                }
                                is InstallationContext.Organisation -> remember(selectedProjection.installationId) {
                                    LightManagementCoordinator(
                                        connectionId = selectedProjection.installationId,
                                        store = store,
                                        transportProvider = {
                                            organisationCoordinator.transportForOrganisation(selectedProjection.installationId)
                                        },
                                    )
                                }
                            }

                            workspaceStates.SaveableStateProvider(id) {
                                InstallationPane(
                                    macStateFor = { runtime.personal(it).state.collectAsState().value },
                                    installationId = id,
                                    composerAttachmentDrafts = workspaceDrafts.getOrPut(id) { ConversationComposerAttachmentDrafts(id) },
                                    installationName = selectedProjection.displayName,
                                    store = store,
                                    projections = projections,
                                    installation = installation,
                                    inboxCoordinator = inboxCoordinator,
                                    conversationCoordinator = conversationCoordinator,
                                    lightManagementCoordinator = lightManagementCoordinator,
                                    desktopCoordinator = desktopCoordinator,
                                    pushSyncCoordinator = pushSyncCoordinator,
                                    routedOpenTarget = routedOpenTarget,
                                    onConsumeRoutedOpenTarget = { routedOpenTarget = null },
                                    onImmersiveConversationChanged = { isImmersiveConversationOpen = it },
                                    // A box row that names another installation switches there first; the open
                                    // is then carried to that installation's pane (BoxRowOpen).
                                    onOpenNeedsYouEntry = { entry ->
                                        if (entry.installationId != selectedProjection.installationId) {
                                            switchInstallation(entry.installationId)
                                        }
                                        boxRowOpen = BoxRowOpen.of(entry)
                                    },
                                    boxRowOpen = boxRowOpen,
                                    onConsumeBoxRowOpen = { boxRowOpen = null },
                                    othersInboxRevision = othersInboxRevision,
                                    othersUnreachable = othersUnreachable,
                                    othersCacheRevision = othersCacheRevision,
                                    // This pane has just read its inbox from the server: it is reached,
                                    // and the others are read now too.
                                    onInboxRead = {
                                        othersUnreachable = othersUnreachable - selectedProjection.installationId
                                        othersInboxRevision += 1
                                    },
                                    // This pane's own read did not get through, or did and was refused:
                                    // said the same way of this installation as the round says it of the others.
                                    onInboxReadFailed = { err ->
                                        val id = selectedProjection.installationId
                                        othersUnreachable =
                                            if (OthersInboxRead.unreachableAfter(err)) othersUnreachable + id else othersUnreachable - id
                                    },
                                    // The 「我」 tab (INV-2763): what the activity holds, and the flows
                                    // only the shell can open — pairing, organisation sign-in, removal.
                                    appearanceState = appearanceState,
                                    appLock = appLock,
                                    onMeVisibilityChanged = { showingMe = it },
                                    openMe = openMeFor == id,
                                    onMeOpened = { if (openMeFor == id) openMeFor = null },
                                    onMeSwitch = { target -> switchInstallation(target, keepMe = true) },
                                    onMeAddPersonalPairing = { scan ->
                                        pairInitialUri = null
                                        pairingError = null
                                        startPairingWithCamera = scan
                                        activeModal = ActiveModal.PairPersonalMac
                                    },
                                    onMeAddOrganisation = {
                                        organisationCoordinator.resetOnboarding()
                                        activeModal = ActiveModal.AddOrganisation()
                                    },
                                    onMeOrganisationSignInAgain = { origin ->
                                        openOrganisationOffer(QrScanOutcome.OrganisationDiscoveryOffer(origin))
                                    },
                                    onMeRemoveOrganisation = { id ->
                                        scope.launch { runCatching { organisationCoordinator.signOut(id) } }
                                    },
                                    onMeRemovePersonalMac = { pendingMacRemoval = store.findById(it) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    pendingMacRemoval?.let { installation ->
        UnpairMacConfirmation(
            name = installation.displayName,
            onDismiss = { pendingMacRemoval = null },
            onConfirm = {
                pendingMacRemoval = null
                unpairLocalMac(installation)
            },
        )
    }

    pendingOrganisationConfirmation?.let { pending ->
        OrganisationDiscoveryConfirmationDialog(
            offer = pending,
            onCancel = {
                login?.finish(End.CANCELLED)
                externalOrganisationConfirmationGate.cancel(pending.scanKey)
                closeOrganisationConfirmation(pending)
            },
            onContinue = {
                val confirmed = externalOrganisationConfirmationGate.continueToSignIn(pending.scanKey)
                closeOrganisationConfirmation(pending)
                if (confirmed != null) openOrganisationOffer(pending)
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
                        stringResource(R.string.shell_step_up_no_screen_lock_body, prompt.expectedCode),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = typedCode,
                        onValueChange = { typedCode = it.take(2) },
                        singleLine = true,
                        label = { Text(stringResource(R.string.shell_step_up_enter_code, prompt.expectedCode)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { prompt.deferred.complete(typedCode) },
                    enabled = typedCode.length == 2,
                ) {
                    Text(stringResource(R.string.shell_step_up_confirm))
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        prompt.deferred.completeExceptionally(StepUpCancelledException("User cancelled explicit challenge"))
                    },
                ) {
                    Text(stringResource(R.string.pairing_cancel))
                }
            },
        )
    }
}

internal fun installationLabel(name: String, kind: InstallationConnection.Kind, organisation: String): String {
    val tag = when (kind) {
        InstallationConnection.Kind.PERSONAL_MAC -> "Mac"
        InstallationConnection.Kind.ORGANISATION -> organisation
    }
    return if (name.contains(tag, ignoreCase = true)) name else "$name · $tag"
}

/**
 * The installation switcher at the top (`INV-2760`): the current installation's name with its
 * presence dot, and the others one tap away in a dropdown — instead of the row of chips it was,
 * which ran off the screen once there were a few installations.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopLevelInstallationSwitcherBar(
    projections: List<NeedsYouProjection>,
    activeInstallationId: String?,
    onSelectInstallation: (String) -> Unit,
    unavailableCounts: Set<String> = emptySet(),
) {
    if (projections.isEmpty()) return
    val organisationKindTag = stringResource(R.string.shell_installation_kind_organisation)
    val active = projections.firstOrNull { it.installationId == activeInstallationId } ?: projections.first()
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        val activeDot = presenceDot(active.presence)
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                // The switcher opens a menu from here; it is not a text field, so the primary anchor is the one.
                .menuAnchor(MenuAnchorType.PrimaryNotEditable),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = activeDot,
                    style = MaterialTheme.typography.titleSmall,
                    color = presenceColor(active.presence),
                )
                Text(
                    text = installationLabel(active.displayName, active.kind, organisationKindTag),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(R.string.shell_switch),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(text = "▾", color = MaterialTheme.colorScheme.primary)
            }
        }
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (item in projections) {
                val current = item.installationId == active.installationId
                DropdownMenuItem(
                    modifier = Modifier.semantics { selected = current },
                    text = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = presenceDot(item.presence),
                                style = MaterialTheme.typography.titleSmall,
                                color = presenceColor(item.presence),
                            )
                            Text(
                                installationLabel(item.displayName, item.kind, organisationKindTag),
                                modifier = Modifier.weight(1f),
                            )
                            if (item.needsYouCount > 0 && item.installationId !in unavailableCounts) {
                                Badge {
                                    Text(item.needsYouCount.toString())
                                }
                            }
                        }
                    },
                    trailingIcon = if (current) {
                        { Text(stringResource(R.string.shell_installation_current)) }
                    } else null,
                    onClick = {
                        expanded = false
                        onSelectInstallation(item.installationId)
                    },
                )
            }
        }
    }
}

@Composable
private fun UnpairMacConfirmation(name: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.shell_unpair_title, name)) },
        text = { Text(stringResource(R.string.shell_unpair_message)) },
        confirmButton = {
            Button(onClick = onConfirm) { Text(stringResource(R.string.shell_unpair_confirm)) }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.pairing_cancel)) }
        },
    )
}

/** The switcher's presence dot: full for online, half for a sleeping host, empty for unreachable. */
private fun presenceDot(presence: InstallationPresence): String = when (presence) {
    InstallationPresence.OnlineDirect, InstallationPresence.OnlineRelay -> "●"
    is InstallationPresence.HostSleeping -> "◐"
    is InstallationPresence.Disconnected -> "○"
}

@Composable
private fun presenceColor(presence: InstallationPresence) = when (presence) {
    InstallationPresence.OnlineDirect, InstallationPresence.OnlineRelay -> MaterialTheme.colorScheme.primary
    is InstallationPresence.HostSleeping -> MaterialTheme.colorScheme.tertiary
    is InstallationPresence.Disconnected -> MaterialTheme.colorScheme.outline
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
                    if (dest == WorkspacePrimaryDestination.MATTERS && needsYouCount > 0) {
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
                label = { Text(stringResource(dest.label)) },
                modifier = Modifier.testTag("shell-tab-${dest.name.lowercase()}"),
            )
        }
    }
}

@Composable
private fun EmptyInstallationsPane(
    onStartPersonalPairing: (scan: Boolean) -> Unit,
    onStartOrganisationSignIn: () -> Unit,
) {
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    if (showDiagnostics) {
        BackHandler { showDiagnostics = false }
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
            TextButton(onClick = { showDiagnostics = false }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.health_back))
            }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(R.string.health_title),
                    modifier = Modifier.padding(vertical = 8.dp),
                    style = MaterialTheme.typography.titleLarge,
                )
                HealthSettings()
            }
        }
        return
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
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
        Button(onClick = { onStartPersonalPairing(true) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.pairing_scan))
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { onStartPersonalPairing(false) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.pairing_paste))
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = onStartOrganisationSignIn,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.pairing_organisation))
        }
        TextButton(onClick = { showDiagnostics = true }) {
            Text(stringResource(R.string.health_title))
        }
    }
}

/**
 * The one pane both installation kinds share (`INV-2760`): the three tabs, the matters tab's three
 * segments, the deep-link routing, the roster and the bottom bar are written once here; what
 * differs between the kinds is read from [installation].
 *
 * Two discounts are known in what adds up over every installation ([NeedsYouTotals]): an
 * installation this phone cannot reach is not counted — the box names it instead. What waits is
 * recomputed whenever the app is open — every reachable installation's inbox is read then, and
 * an installation that is not this pane's own is taken from what that read left in its cache;
 * while the app is closed the badge only follows the push-updated count of the one installation
 * a notification names (`connId`).
 */
@Composable
fun InstallationPane(
    installationId: String,
    installationName: String,
    store: InstallationStore,
    projections: List<NeedsYouProjection>,
    installation: InstallationContext,
    inboxCoordinator: NeedsYouInboxCoordinator,
    conversationCoordinator: ConversationAndBoardCoordinator,
    lightManagementCoordinator: LightManagementCoordinator,
    desktopCoordinator: ReadOnlyDesktopSessionCoordinator,
    pushSyncCoordinator: DevicePushSyncCoordinator?,
    routedOpenTarget: OpenDeepLinkTarget?,
    onConsumeRoutedOpenTarget: () -> Unit,
    onImmersiveConversationChanged: (Boolean) -> Unit,
    onOpenNeedsYouEntry: (NeedsYouEntry) -> Unit,
    personalState: PersonalMacSessionState? = (installation as? InstallationContext.PersonalMac)?.state,
    macStateFor: @Composable (String) -> PersonalMacSessionState? = { personalState },
    // A row of the needs-you box opened at the shell, for the installation whose pane this is (INV-2760).
    boxRowOpen: BoxRowOpen? = null,
    onConsumeBoxRowOpen: () -> Unit = {},
    // Bumped whenever the other installations' inboxes have been read (INV-2760), so the box reads them anew.
    othersInboxRevision: Int = 0,
    // The installations the shell did not get through to on its last round of reads, and a counter
    // that moves once each round is done: the box counts what the round refilled, and leaves out
    // what it could not reach.
    othersUnreachable: Set<String> = emptySet(),
    othersCacheRevision: Int = 0,
    /** Called after this pane read its inbox from the server; the shell then reads the other installations'. */
    onInboxRead: () -> Unit = {},
    // The 「我」 tab (INV-2763): what the activity holds, and the flows only the shell can open.
    appearanceState: MeAppearanceState? = null,
    appLock: MeAppLockController? = null,
    onMeVisibilityChanged: (Boolean) -> Unit = {},
    openMe: Boolean = false,
    onMeOpened: () -> Unit = {},
    onMeSwitch: (String) -> Unit = store::selectActiveInstallation,
    onMeAddPersonalPairing: (scan: Boolean) -> Unit = {},
    onMeAddOrganisation: () -> Unit = {},
    onMeOrganisationSignInAgain: (serverOrigin: String) -> Unit = {},
    onMeRemoveOrganisation: (connectionId: String) -> Unit = {},
    /** Called when this pane's read of its own inbox failed (`INV-2760`): the shell keeps whether the installation is reached. */
    onInboxReadFailed: (Throwable) -> Unit = {},
    onMeRemovePersonalMac: (installationId: String) -> Unit = {},
    composerAttachmentDrafts: ConversationComposerAttachmentDrafts =
        remember(installationId) { ConversationComposerAttachmentDrafts(installationId) },
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val connectionId = installationId

    // Kept by name: a tab this version no longer has comes back as the first screen (SavedTabs.kt).
    var activeDest by rememberSaveable(connectionId, stateSaver = destinationSaver) { mutableStateOf(WorkspacePrimaryDestination.CONVERSATIONS) }
    LaunchedEffect(openMe) {
        if (openMe) {
            activeDest = WorkspacePrimaryDestination.ME
            onMeOpened()
        }
    }
    // The segment the matters tab lands on when nothing waits; a tap on the tab overrides it while something does.
    var focusRoutine by remember(connectionId) { mutableStateOf<String?>(null) }
    var segment by rememberSaveable(connectionId, stateSaver = mattersSegmentSaver) { mutableStateOf(MattersSegment.BOARD_DELIVERABLES) }
    val destinationStateHolder = rememberSaveableStateHolder()
    val firstReply = remember(connectionId) { FirstReply() }
    DisposableEffect(firstReply) {
        onDispose { firstReply.finish(End.ABANDONED) }
    }
    val quietHoursSync = remember(connectionId, scope) { QuietHoursSync(scope) }
    var highlightedInboxId by remember(connectionId) { mutableStateOf<String?>(null) }
    var notificationItemUnavailable by remember(connectionId) { mutableStateOf(false) }
    var notificationWorkUnavailable by remember(connectionId) { mutableStateOf(false) }
    // INV-2762: the task whose detail stands over this pane, opened from a row of 需要你 or of 任务.
    var taskDetailWorkId by remember(connectionId) { mutableStateOf<String?>(null) }
    var taskDetailReadOnly by remember(connectionId) { mutableStateOf(false) }
    var notificationWork by remember(connectionId) { mutableStateOf<WorkItemSummary?>(null) }
    // Bumped after a decision made in the detail, so the task list reads what changed.
    var taskListRevision by remember(connectionId) { mutableIntStateOf(0) }
    var selectedConversationId by rememberSaveable(connectionId) { mutableStateOf<String?>(null) }
    var requestedDeliverableId by remember(connectionId) { mutableStateOf<String?>(null) }
    var inboxItems by remember(inboxCoordinator, installation.cacheKey) {
        mutableStateOf(inboxCoordinator.readCachedItems())
    }
    var reconnectInboxRead by remember(inboxCoordinator) { mutableStateOf<ReconnectedInbox?>(null) }
    var conversationDirectoryRevision by remember(connectionId) { mutableIntStateOf(0) }
    var devices by remember(connectionId) { mutableStateOf<List<PairedDeviceSummary>>(emptyList()) }
    var syncError by remember(connectionId) { mutableStateOf<String?>(null) }
    // How this pane's own last failed refresh ended, for its connection's sentence (INV-2763):
    // 「连不上服务器」 and 「登录过期了」 are told apart only by this memory of the refresh.
    var orgConnectionFailure by remember(connectionId) { mutableStateOf<ConnectionFailure?>(null) }
    // The live desktop watches over the conversations tab (INV-2760); closing returns to what was there.
    var desktopViewerOpen by remember(connectionId) { mutableStateOf(false) }
    // The agent whose desktop was asked for (`INV-2760`): a roster row's icon names its own agent
    // and a conversation's icon the agent of that conversation. Without one the viewer takes the
    // first agent that has a desktop.
    var desktopViewerAgentId by remember(connectionId) { mutableStateOf<String?>(null) }
    // Whether the conversations tab shows the directory (全部对话) instead of the roster.
    var directoryRequested by remember(connectionId) { mutableStateOf(false) }

    // The roster's inputs (INV-2760), all read from this phone first: the agents, the conversations,
    // what waits, what is under way, and what the person has already seen.
    var rosterAgents by remember(connectionId) {
        mutableStateOf(lightManagementCoordinator.readCachedAgents())
    }
    var rosterConversations by remember(connectionId) {
        mutableStateOf(conversationCoordinator.readCachedConversations())
    }
    // Whether what the roster holds of the conversations is the whole list (`INV-2760`): a
    // conversation may be called gone only from a list that was read to its end.
    var rosterConversationsComplete by remember(connectionId) { mutableStateOf(false) }
    var doingByAgent by remember(connectionId) { mutableStateOf<Map<String, Int>>(emptyMap()) }
    // The agents whose `main` conversation could not be looked up to the end (`INV-2760`): a tap
    // looks again before offering to start one.
    var rosterUnresolvedAgents by remember(connectionId) {
        // Until the list or a lookup says: an agent whose main conversation is not among those
        // held is not known either way — not known to have none.
        mutableStateOf(
            lightManagementCoordinator.readCachedAgents().map { it.id }
                .filter { Roster.mainConversationOf(conversationCoordinator.readCachedConversations(), it) == null }
                .toSet(),
        )
    }
    // Said on the roster when a tap could not be answered.
    var rosterNotice by remember(connectionId) { mutableStateOf<String?>(null) }
    val rosterLookupFailed = stringResource(R.string.roster_lookup_failed)
    // The revision of the conversation directory this pane last took a change from. The one at
    // composition is not a change: the roster's own read covers it.
    var directoryRevisionSeen by remember(connectionId) { mutableIntStateOf(conversationDirectoryRevision) }
    var readMarkers by remember(connectionId) {
        mutableStateOf(ConversationReadMarkers { store.openOfflineStore(connectionId) }.lastOpened())
    }
    // Bumped whenever the roster comes back into view, so it reads what changed while it was away.
    var rosterRevision by remember(connectionId) { mutableIntStateOf(0) }
    var rosterTeamFilter by rememberSaveable(connectionId) { mutableStateOf<String?>(null) }
    // The agent a new-conversation flow was asked for from the roster; consumed by the directory's sheet.
    var newConversationForAgentId by remember(connectionId) { mutableStateOf<String?>(null) }

    // How the open conversation came to be open (INV-2760). A value, not a holder of the open id —
    // the id stays its own saveable state — so the rules about what moves it are kept in one place.
    // A process death keeps the open id but not this; the rules then hold nothing and nothing is
    // closed behind the person's back.
    var selection by remember(connectionId) { mutableStateOf<ConversationSelection?>(null) }
    var sidechatId by rememberSaveable(connectionId) { mutableStateOf<String?>(null) }
    var sidechatParent by rememberSaveable(connectionId) { mutableStateOf<String?>(null) }
    var scrollToLatestConversationId by remember(connectionId) { mutableStateOf<String?>(null) }

    val isOnline = installation.online
    val isPersonalMac = installation is InstallationContext.PersonalMac

    var confirmUnpair by remember(connectionId) { mutableStateOf(false) }
    if (confirmUnpair) {
        UnpairMacConfirmation(
            name = installationName,
            onDismiss = { confirmUnpair = false },
            onConfirm = {
                confirmUnpair = false
                (installation as? InstallationContext.PersonalMac)?.let { it.onUnpairMac() }
            },
        )
    }

    fun accessRemoved() {
        (installation as? InstallationContext.Organisation)?.let { org ->
            org.onAccessRemoved(org.projection.displayName)
        }
    }

    // The thing waiting whose row asked for the card (`INV-2760`). A conversation can hold more
    // than one; the dock shows the card of the one that was tapped, not the first by rank. It is
    // asked for by opening the conversation from that row, and for that open only.
    var dockCardUpInboxId by remember(connectionId) { mutableStateOf<String?>(null) }

    /**
     * A conversation is opened, from wherever: remembered for its `updatedAt` so what changes
     * after this is news on the roster (INV-2760), and anything it displaced is put away.
     */
    fun openConversation(
        conversationIdToOpen: String,
        origin: ConversationSelection.Origin,
        scrollToLatest: Boolean = false,
    ) {
        selectedConversationId = conversationIdToOpen
        scrollToLatestConversationId = conversationIdToOpen.takeIf { scrollToLatest }
        desktopViewerOpen = false
        directoryRequested = false
        // Opened from anywhere but a row of the needs-you box: nothing is asked for on the dock
        // this time, whatever the open before asked for.
        if (origin != ConversationSelection.Origin.INBOX) dockCardUpInboxId = null
        val markers = ConversationReadMarkers { store.openOfflineStore(connectionId) }
        val updatedAt = conversationCoordinator.readCachedConversations()
            .firstOrNull { it.id == conversationIdToOpen }?.updatedAt
        // The rules follow where the person went, whatever becomes of the marker: a marker write
        // that fails must not leave them pointing at the conversation just left.
        selection = ConversationSelectionRules.opened(conversationIdToOpen, null, origin)
        runCatching { markers.opened(conversationIdToOpen, updatedAt) }
        readMarkers = ConversationReadMarkers { store.openOfflineStore(connectionId) }.lastOpened()
    }

    /**
     * An agent is opened from the roster: its main conversation when it has one; none yet, and
     * the existing new-conversation flow opens with the agent chosen (INV-2760).
     */
    fun openAgentFromRoster(row: RosterRow) {
        rosterNotice = null
        // Where the person is, when a lookup begins and when it ends: a tap on another row, a box
        // row, a tab — any of these while the lookup was made is their later choice, and it stands.
        fun whereThePersonIs(): List<Any?> =
            listOf(selectedConversationId, activeDest, segment, desktopViewerOpen, directoryRequested)
        fun openMain(conversationId: String) {
            selection = ConversationSelectionRules.afterAgentTapped(row.copy(mainConversationId = conversationId), selection)
            openConversation(conversationId, ConversationSelection.Origin.ROSTER)
        }
        fun startNew() {
            directoryRequested = true
            newConversationForAgentId = row.agentId
        }
        // Offline there is no lookup to make: an agent not known either way is said so, and
        // nothing is asked; one known to have no conversation still starts one.
        when (val first = nextAgentTap(row, rosterUnresolvedAgents, canLookUp = isOnline)) {
            is AgentTap.Open -> openMain(first.conversationId)
            AgentTap.StartNew -> startNew()
            AgentTap.SayNotLookedUp -> rosterNotice = rosterLookupFailed
            // Not known either way: looked up now, and what that says is done — once, and only
            // if the person went nowhere else while it was looked up.
            AgentTap.LookUpAgain -> {
                val before = whereThePersonIs()
                scope.launch {
                    val lookup = conversationCoordinator.findMainConversations(listOf(row.agentId))
                    rosterUnresolvedAgents = rosterUnresolvedAgents - row.agentId + lookup.unresolved
                    val conversations = conversationCoordinator.readCachedConversations()
                    rosterConversations = conversations
                    if (!lookupStillApplies(before, whereThePersonIs())) return@launch
                    val lookedUp = row.copy(
                        mainConversationId = Roster.mainConversationOf(conversations, row.agentId)?.id ?: row.mainConversationId,
                    )
                    when (val next = nextAgentTap(lookedUp, rosterUnresolvedAgents, lookup)) {
                        is AgentTap.Open -> openMain(next.conversationId)
                        AgentTap.StartNew -> startNew()
                        // Looked up once more and still not to its end: said, and nothing offered.
                        AgentTap.SayNotLookedUp -> rosterNotice = rosterLookupFailed
                        AgentTap.LookUpAgain -> Unit
                    }
                }
            }
        }
    }

    /**
     * The deep links' tab mapping, written once (`INV-2760`): `NEEDS_YOU` lands on 事 › 需要你 with
     * the card highlighted, `BOARD_DELIVERABLES` on 事 › 任务, `CONVERSATIONS` on 对话 with
     * the conversation opened. Whatever was open steps aside.
     */
    fun applyFocusTab(target: OpenDeepLinkTarget) {
        desktopViewerOpen = false
        when (target.preferredTab) {
            OpenDeepLinkTarget.FocusTab.NEEDS_YOU -> {
                selectedConversationId = null
                segment = MattersSegment.NEEDS_YOU
                activeDest = WorkspacePrimaryDestination.MATTERS
                highlightedInboxId = target.inboxId
            }
            OpenDeepLinkTarget.FocusTab.CONVERSATIONS -> {
                activeDest = WorkspacePrimaryDestination.CONVERSATIONS
                target.conversationId?.let { openConversation(it, ConversationSelection.Origin.LIST) }
            }
            OpenDeepLinkTarget.FocusTab.BOARD_DELIVERABLES -> {
                selectedConversationId = null
                segment = MattersSegment.BOARD_DELIVERABLES
                activeDest = WorkspacePrimaryDestination.MATTERS
            }
        }
    }

    // Bumped to ask the open conversation to raise its dock's card, and put back to nothing once it
    // did, so that a conversation opened later does not raise its own.
    var dockCardUpRequest by remember(connectionId) { mutableIntStateOf(0) }

    /**
     * A row of the needs-you box (INV-2760): a thing that waits in a conversation opens that
     * conversation with its card up on the dock; one that belongs to no conversation opens on
     * 事 › 需要你 with its card lit.
     */
    fun applyBoxRowOpen(open: BoxRowOpen) {
        desktopViewerOpen = false
        highlightedInboxId = open.inboxId
        when (open) {
            is BoxRowOpen.InConversation -> {
                openConversation(open.conversationId, ConversationSelection.Origin.INBOX)
                activeDest = WorkspacePrimaryDestination.CONVERSATIONS
                dockCardUpInboxId = open.inboxId
                dockCardUpRequest++
            }
            is BoxRowOpen.OnNeedsYou -> {
                selectedConversationId = null
                segment = MattersSegment.NEEDS_YOU
                activeDest = WorkspacePrimaryDestination.MATTERS
            }
        }
    }

    LaunchedEffect(boxRowOpen, connectionId) {
        val open = boxRowOpen ?: return@LaunchedEffect
        if (open.installationId != connectionId) return@LaunchedEffect
        applyBoxRowOpen(open)
        onConsumeBoxRowOpen()
    }

    // INV-2762: the task's detail stands over this pane wherever it was opened from — a row of
    // 需要你, a row or a card of 任务. Its decisions go through the inbox coordinator; afterwards
    // the inbox and the task list read again.
    taskDetailWorkId?.let { detailWorkId ->
        WorkDetailDialog(
            workId = detailWorkId,
            coordinator = conversationCoordinator,
            inboxCoordinator = inboxCoordinator.takeUnless { taskDetailReadOnly },
            isOnline = isOnline,
            initialWork = notificationWork?.takeIf { it.id == detailWorkId },
            inboxItems = inboxItems,
            resolveDeliverablePreview = { deliverableId, forceRefresh ->
                conversationCoordinator.resolveDeliverablePreview(deliverableId, forceRefresh = forceRefresh)
            },
            onOpenConversation = { conversationIdToOpen ->
                taskDetailWorkId = null
                openConversation(conversationIdToOpen, ConversationSelection.Origin.BOARD)
                activeDest = WorkspacePrimaryDestination.CONVERSATIONS
            },
            onOpenWork = { workIdToOpen -> taskDetailWorkId = workIdToOpen },
            onInboxItemsChanged = { inboxItems = it },
            onWorkChanged = { taskListRevision += 1 },
            onDismiss = {
                taskDetailWorkId = null
                taskDetailReadOnly = false
                notificationWork = null
            },
        )
    }

    LaunchedEffect(activeDest, selectedConversationId, desktopViewerOpen) {
        onMeVisibilityChanged(activeDest == WorkspacePrimaryDestination.ME)
        onImmersiveConversationChanged(
            activeDest == WorkspacePrimaryDestination.CONVERSATIONS &&
                (selectedConversationId != null || desktopViewerOpen)
        )
    }

    // Haptics when a new Needs-You item arrives online
    var inboxHapticSnap by remember(connectionId) {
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

    LaunchedEffect(routedOpenTarget, connectionId) {
        val target = routedOpenTarget ?: return@LaunchedEffect
        val resolved = LumenBoxDeepLinkRouter.resolveTargetConnection(store, target)
        if (resolved?.id != connectionId) return@LaunchedEffect
        notificationItemUnavailable = false
        notificationWorkUnavailable = false
        notificationWork = null
        taskDetailReadOnly = false
        val org = installation as? InstallationContext.Organisation
        val personalTransport = (installation as? InstallationContext.PersonalMac)?.notificationTransport
        val seq = target.seq
        fun showWorkBoard() {
            taskDetailWorkId = null
            selectedConversationId = null
            desktopViewerOpen = false
            segment = MattersSegment.BOARD_DELIVERABLES
            activeDest = WorkspacePrimaryDestination.MATTERS
        }
        suspend fun showNotificationWork(id: String, transport: ApiTransport? = null) {
            showWorkBoard()
            val read = OthersInboxRead.read { conversationCoordinator.getWork(id, transport) }
            if (activeDest == WorkspacePrimaryDestination.MATTERS && segment == MattersSegment.BOARD_DELIVERABLES) {
                notificationWork = read.getOrNull()?.takeIf { it.id == id }
                taskDetailWorkId = notificationWork?.id
                notificationWorkUnavailable = taskDetailWorkId == null
            }
        }
        val hintedWork = target.preferredTab == OpenDeepLinkTarget.FocusTab.BOARD_DELIVERABLES
        if (seq != null && seq >= 0 && target.connId == resolved.connId &&
            (personalTransport != null || org != null)
        ) {
            // Open the inbox immediately, but do not highlight a cached or unverified approval.
            taskDetailWorkId = null
            val unverified = target.copy(inboxId = null, workId = null, conversationId = null)
            if (hintedWork) showWorkBoard() else applyFocusTab(unverified)
            try {
                val transport = org?.coordinator?.transportForOrganisation(connectionId, resolved.connId)
                    ?: personalTransport?.invoke(resolved)
                val summary = transport?.let { fetchWakeNotification(it, seq) }
                if (summary?.kind == "work" && store.findByConnId(resolved.connId)?.id == connectionId) {
                    summary.targetWorkId?.let { showNotificationWork(it, transport) }
                    onConsumeRoutedOpenTarget()
                    return@LaunchedEffect
                }
                val focusedTarget = summary?.let {
                    unverified.copy(inboxId = it.inboxId, workId = it.workId)
                }
                val refreshed = if (focusedTarget?.inboxId != null) {
                    inboxCoordinator.refreshInbox(transport, session = resolved)
                } else null
                if (store.findByConnId(resolved.connId)?.id == connectionId) {
                    refreshed?.let { inboxItems = it; onInboxRead() }
                    if (activeDest == WorkspacePrimaryDestination.MATTERS && segment == MattersSegment.NEEDS_YOU) {
                        val pending = refreshed.orEmpty().any { it.id == focusedTarget?.inboxId }
                        if (focusedTarget != null && pending) {
                            applyFocusTab(focusedTarget)
                        } else {
                            notificationItemUnavailable = true
                        }
                    }
                }
                if (hintedWork && summary == null) notificationWorkUnavailable = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ApiEnvelopeException) {
                if (error.envelope.isAccessRemoved && org != null) org.onAccessRemoved(org.projection.displayName)
                if (error.envelope.isAccessRemoved && personalTransport != null) {
                    LumenBoxMessagingBridge.cancelConnectionNotifications(context, resolved.connId)
                }
                if (hintedWork) notificationWorkUnavailable = true else notificationItemUnavailable = true
            } catch (_: Exception) {
                if (hintedWork) notificationWorkUnavailable = true else notificationItemUnavailable = true
            }
        } else if (hintedWork) {
            if (seq == null) target.workId?.let { showNotificationWork(it) }
            else {
                showWorkBoard()
                notificationWorkUnavailable = true
            }
        } else applyFocusTab(target)
        onConsumeRoutedOpenTarget()
    }

    /** The full refresh the organisation pane does when it comes up and when the person syncs again. */
    suspend fun refreshOrganisation() {
        val org = installation as? InstallationContext.Organisation ?: return
        syncError = null
        try {
            inboxCoordinator.flushPendingDecisions()
            lightManagementCoordinator.flushPendingConversationCreations()
            conversationCoordinator.flushPendingConversationsQueue()
            conversationCoordinator.syncDurableChanges()
            OthersInboxRead.read { inboxCoordinator.refreshInbox() }
                .onSuccess { inboxItems = it; onInboxRead() }
                .onFailure { err ->
                    onInboxReadFailed(err)
                    throw err
                }
            devices = org.coordinator.listDevices(connectionId)
            runCatching { pushSyncCoordinator?.syncConnectionPush(connectionId) }
            // A refresh that went through says nothing about a failure any more (INV-2763).
            orgConnectionFailure = null
        } catch (err: ApiEnvelopeException) {
            if (err.envelope.isAccessRemoved) {
                org.onAccessRemoved(org.projection.displayName)
                return
            }
            syncError = context.getString(R.string.shell_sync_failed, err.envelope.code, err.envelope.error)
            orgConnectionFailure = ConnectionStatuses.failureOf(err)
        } catch (err: Throwable) {
            syncError = err.failureText(context)
            orgConnectionFailure = ConnectionStatuses.failureOf(err)
        }
    }

    // The reconnect and the access-removed word differ by kind; both are fixed for the pane's life.
    val onPaneReconnect: () -> Unit = if (installation is InstallationContext.PersonalMac) {
        installation.onReconnect
    } else {
        { scope.launch { refreshOrganisation() } }
    }
    val onPaneAccessRemoved: (() -> Unit)? = if (installation is InstallationContext.Organisation) {
        { accessRemoved() }
    } else {
        null
    }
    val approvalRecovery = when (installation) {
        is InstallationContext.Organisation -> store.findById(connectionId)?.serverOriginOrRelayUrl?.let { origin ->
            ApprovalRecovery(R.string.me_action_sign_in_again) { onMeOrganisationSignInAgain(origin) }
        }
        is InstallationContext.PersonalMac -> ApprovalRecovery(R.string.me_add_pair_scan) { onMeAddPersonalPairing(true) }
    }
    val remoteRevision by conversationCoordinator.remoteWorkRevision.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // A personal relay can go quiet without an offline transition. Recheck pending decisions
    // while visible, including mark-done on another device without an answer event.
    LaunchedEffect(inboxCoordinator, isOnline, lifecycle, inboxItems.isNotEmpty()) {
        if (installation !is InstallationContext.PersonalMac || !isOnline || inboxItems.isEmpty()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (inboxItems.isNotEmpty()) {
                delay(10_000)
                OthersInboxRead.read { inboxCoordinator.refreshInbox() }
                    .onSuccess {
                        if (it != inboxItems) taskListRevision++
                        inboxItems = it
                        onInboxRead()
                    }
                    .onFailure { onInboxReadFailed(it) }
            }
        }
    }
    var previousApprovals by remember(inboxCoordinator) {
        mutableStateOf(inboxItems.filterIsInstance<InboxDecisionItem.ToolApproval>())
    }
    LaunchedEffect(inboxCoordinator, inboxItems, isOnline, othersInboxRevision, reconnectInboxRead) {
        val current = inboxItems.filterIsInstance<InboxDecisionItem.ToolApproval>()
        if (!isOnline) return@LaunchedEffect
        if (previousApprovals.isEmpty() && current.isEmpty() && inboxCoordinator.approvals.notices.value.isEmpty()) {
            return@LaunchedEffect
        }
        try {
            val reconciled = inboxCoordinator.reconcileApprovals(previousApprovals)
            previousApprovals = reconciled.filterIsInstance<InboxDecisionItem.ToolApproval>()
            inboxItems = reconciled
        } catch (err: CancellationException) {
            throw err
        } catch (err: ApiEnvelopeException) {
            if (err.envelope.isAccessRemoved || err.statusCode in setOf(401, 403)) {
                previousApprovals = emptyList()
                inboxItems = emptyList()
                if (err.envelope.isAccessRemoved) accessRemoved()
            }
        } catch (_: Exception) {
            // No authoritative result. Keep the last inbox until the next sync.
        }
    }
    // The 「我」 tab's 设备 section revokes an organisation device (or signs this phone out) here,
    // where the list and the access-removed word live (INV-2763).
    val onMeRevokeOrganisationDevice: (String) -> Unit = if (installation is InstallationContext.Organisation) {
        { deviceId ->
            scope.launch {
                runCatching {
                    if (installation.coordinator.revokeDevice(connectionId, deviceId)) {
                        // A sign-out of this phone wipes the installation; the list reads empty,
                        // and the pane is switched by the store's own flow.
                        devices = installation.coordinator.listDevices(connectionId)
                    }
                }.onFailure { err ->
                    if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                        installation.onAccessRemoved(installation.projection.displayName)
                    }
                }
            }
        }
    } else {
        {}
    }

    when (installation) {
        is InstallationContext.Organisation -> {
            val org = installation
            LaunchedEffect(connectionId, inboxCoordinator) {
                refreshOrganisation()
            }

            LaunchedEffect(connectionId, inboxCoordinator) {
                runCatching {
                    conversationCoordinator.collectOrganisationGlobalEventsStreamWithRecovery(
                        onDurableEvent = { inboxItems = inboxCoordinator.readCachedItems() },
                        onDurableCatchUp = {
                            val refreshed = inboxCoordinator.replayDecisionsAfterReconnect()
                            inboxItems = refreshed?.items ?: inboxCoordinator.readCachedItems()
                            if (refreshed != null) reconnectInboxRead = refreshed
                            if (refreshed?.items != null) onInboxRead()
                        },
                        onConversationDirectoryChanged = { conversationDirectoryRevision += 1 },
                    )
                }.onFailure { err ->
                    if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                        org.onAccessRemoved(org.projection.displayName)
                    }
                }
            }
        }

        is InstallationContext.PersonalMac -> {
            LaunchedEffect(isOnline) {
                if (!isOnline) return@LaunchedEffect
                runCatching {
                    inboxCoordinator.flushPendingDecisions()
                    lightManagementCoordinator.flushPendingConversationCreations()
                    conversationCoordinator.flushPendingConversationsQueue()
                    conversationCoordinator.syncDurableChanges()
                    OthersInboxRead.read { inboxCoordinator.refreshInbox() }
                        .onSuccess { inboxItems = it; onInboxRead() }
                        .onFailure { err ->
                            onInboxReadFailed(err)
                            throw err
                        }
                    pushSyncCoordinator?.syncConnectionPush(connectionId)
                }
                runCatching {
                    conversationCoordinator.collectGlobalEventsStream {
                        inboxItems = inboxCoordinator.readCachedItems()
                    }
                }
            }
        }
    }

    // The roster is the conversations tab's standing face: the directory (全部对话) is asked for
    // for a visit, and the roster is there again when the person comes back to the tab (INV-2760).
    LaunchedEffect(activeDest) {
        if (activeDest != WorkspacePrimaryDestination.CONVERSATIONS) directoryRequested = false
    }

    val rosterVisible = activeDest == WorkspacePrimaryDestination.CONVERSATIONS &&
        selectedConversationId == null && !directoryRequested && !desktopViewerOpen

    // The roster reads what it keeps whenever it comes back into view, and refreshes online (INV-2760).
    LaunchedEffect(rosterVisible) {
        if (rosterVisible) rosterRevision += 1
    }
    var rosterRead by remember(connectionId, isOnline, rosterRevision) {
        mutableStateOf(if (isOnline) RosterRead.LOADING else RosterRead.OFFLINE)
    }
    LaunchedEffect(connectionId, isOnline, rosterRevision) {
        if (!rosterVisible) return@LaunchedEffect
        rosterConversations = conversationCoordinator.readCachedConversations()
        rosterAgents = lightManagementCoordinator.readCachedAgents()
        readMarkers = ConversationReadMarkers { store.openOfflineStore(connectionId) }.lastOpened()
        rosterNotice = null
        if (!isOnline) {
            // What was counted before may be long over: offline, nothing is said to be under way.
            doingByAgent = emptyMap()
            return@LaunchedEffect
        }
        rosterConversationsComplete = false
        // Every agent, page by page; when the list could not be read to its end, what was kept
        // whole before stays, rather than half a roster.
        val agents = runCatching { lightManagementCoordinator.readAllAgents() }.getOrNull()
        coroutineContext.ensureActive()
        rosterAgents = agents ?: lightManagementCoordinator.readCachedAgents()
        rosterRead = if (agents == null) RosterRead.FAILED else RosterRead.COMPLETE
        // Before the list is read, and after a read that fails: an agent whose main conversation
        // is not among those held is not known either way, and a tap looks before offering
        // anything. Only a list read to its end, or a lookup, settles it.
        rosterUnresolvedAgents = rosterAgents.map { it.id }
            .filter { Roster.mainConversationOf(rosterConversations, it) == null }
            .toSet()
        runCatching {
            val read = conversationCoordinator.refreshConversationsPage(requireConnection = true)
            rosterConversations = read.conversations
            rosterConversationsComplete = read.complete
            rosterUnresolvedAgents = emptySet()
            // The list's newest page holds what changed last. When it is the whole list, every
            // conversation is on it. When it is not, an agent whose own conversation changed before
            // the page's end is missing from it, and the roster would offer to start a
            // conversation the agent already has: such an agent is asked for by name. One the
            // lookup could not finish for is remembered, and a tap looks again before offering.
            if (!read.complete) {
                val unshown = rosterAgents.map { it.id }.filter { Roster.mainConversationOf(read.conversations, it) == null }
                if (unshown.isNotEmpty()) {
                    val lookup = conversationCoordinator.findMainConversations(unshown)
                    rosterUnresolvedAgents = lookup.unresolved
                    rosterConversations = conversationCoordinator.readCachedConversations()
                }
            }
        }
        runCatching {
            // Every page of what is under way, or no number at all: a read that fails leaves the
            // counts unknown, and the rows say working without a number rather than a number they
            // cannot stand behind.
            doingByAgent = conversationCoordinator.countDoingByAgent().orEmpty()
        }.onFailure { doingByAgent = emptyMap() }
    }

    // A change to the directory that came by an event — a conversation added, renamed, removed —
    // is the roster's too, with a conversation open over the roster as well as in view: what the
    // roster holds is read again, and the open conversation is checked against it below.
    LaunchedEffect(conversationDirectoryRevision) {
        if (conversationDirectoryRevision == directoryRevisionSeen) return@LaunchedEffect
        directoryRevisionSeen = conversationDirectoryRevision
        rosterConversations = conversationCoordinator.readCachedConversations()
        readMarkers = ConversationReadMarkers { store.openOfflineStore(connectionId) }.lastOpened()
        // From the cache alone nothing is concluded, and what it holds is not called whole: a
        // long list may have one page of it. Online, the list is read afresh, and says.
        rosterConversationsComplete = false
        if (isOnline) {
            // Until the list says, no agent is known either way.
            rosterUnresolvedAgents = rosterAgents.map { it.id }.toSet()
            runCatching {
                val read = conversationCoordinator.refreshConversationsPage()
                rosterConversations = read.conversations
                rosterConversationsComplete = read.complete
                // An agent the page does not show is not known either way until asked for by name.
                rosterUnresolvedAgents = if (read.complete) {
                    emptySet()
                } else {
                    rosterAgents.map { it.id }.filter { Roster.mainConversationOf(read.conversations, it) == null }.toSet()
                }
            }
        }
    }

    // The list of conversations changed: the open one stays open, unless it is gone from a list
    // read to its end — then nothing is open, and the roster is the first screen again
    // (INV-2760). From a page that stopped short, or from what is cached, nothing is concluded: the
    // conversation may be beyond it. After a process death the rules hold nothing, and what was
    // restored is left as it was.
    LaunchedEffect(rosterConversations, rosterConversationsComplete) {
        val current = selection ?: return@LaunchedEffect
        selection = ConversationSelectionRules.afterConversationsRead(
            current,
            rosterConversations.map { it.id }.toSet(),
            rosterConversationsComplete,
        )
        if (selection == null) selectedConversationId = null
    }

    val rosterRows = remember(rosterAgents, rosterConversations, inboxItems, doingByAgent, readMarkers) {
        Roster.rows(
            RosterInput(
                agents = rosterAgents,
                conversations = rosterConversations,
                inbox = inboxItems,
                doing = doingByAgent,
                lastOpened = readMarkers,
            )
        )
    }
    val rosterTeams = remember(rosterRows) { Roster.teams(rosterRows) }
    val rosterFilteredRows = remember(rosterRows, rosterTeamFilter) {
        if (rosterTeamFilter == null) rosterRows else rosterRows.filter { rosterTeamFilter in it.teams }
    }
    // For each waiting agent, what its tightest item waits for: which waiting word its row says.
    val waitingLevelByAgent = remember(inboxItems) {
        inboxItems
            .mapNotNull { item -> item.agentId?.let { it to item } }
            .groupBy({ (agentId, _) -> agentId }, { (_, item) -> item })
            .mapValues { (_, items) -> NeedsYouOrdering.levelOf(NeedsYouOrdering.sorted(items).first()) }
    }

    /**
     * What waits on the person over every installation (`INV-2760`): each installation's cache
     * read in turn, reachable taken from its presence. Two discounts are known on purpose — an
     * installation this phone cannot reach is not counted (the box names it instead), and work
     * and automations are not added up — and one more in how it is read: an installation that is
     * not this pane's own is read from its cache, which the shell refills whenever this pane has
     * read its own inbox ([othersInboxRevision]).
     */
    val needsYouTotals = remember(inboxItems, projections, othersInboxRevision, othersUnreachable, othersCacheRevision) {
        NeedsYouTotals.of(
            projections.map { projection ->
                InstallationNeedsYou(
                    installationId = projection.installationId,
                    installationName = projection.displayName,
                    // Online by its presence, and reached on the last round of reads.
                    reachable = (projection.presence is InstallationPresence.OnlineDirect ||
                        projection.presence is InstallationPresence.OnlineRelay) && projection.installationId !in othersUnreachable,
                    items = if (projection.installationId == connectionId) {
                        inboxItems
                    } else {
                        NeedsYouInboxCoordinator.readCachedItemsOf(store, projection.installationId)
                    },
                )
            }
        )
    }

    val inImmersiveChat = activeDest == WorkspacePrimaryDestination.CONVERSATIONS &&
        (selectedConversationId != null || desktopViewerOpen)

    Column(modifier = Modifier.fillMaxSize()) {
        if (!inImmersiveChat) {
            when (installation) {
                is InstallationContext.Organisation -> {
                    // Honest offline banner on non-chat tabs if unreachable
                    if (!isOnline) {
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
                                    text = stringResource(R.string.shell_offline_cache_banner, installationName),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedButton(onClick = { scope.launch { refreshOrganisation() } }) {
                                    Text(stringResource(R.string.organisation_discovery_retry))
                                }
                            }
                        }
                    }

                    syncError?.let { msg ->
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
                }

                is InstallationContext.PersonalMac -> {
                    // Honest host connectivity / sleep status strip outside full-screen chat
                    when (val state = installation.state) {
                        is PersonalMacSessionState.HostSleeping -> {
                            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                HostSleepingBanner(
                                    lastSeenAt = state.lastSeenAt,
                                    reason = state.reason,
                                    onRetryWakeConnect = installation.onReconnect,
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
                                        Text(stringResource(R.string.shell_mac_offline, state.displayName), style = MaterialTheme.typography.labelLarge)
                                        LocalFormats.conversationMoment(context, state.lastSeenAt)?.let {
                                            Text(stringResource(R.string.shell_last_online, it), style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                    OutlinedButton(onClick = installation.onReconnect) {
                                        Text(stringResource(R.string.shell_reconnect))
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
                                    stringResource(R.string.shell_mac_reconnecting, state.displayName),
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
                                    stringResource(R.string.shell_mac_pairing, state.displayName),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                )
                            }
                        }

                        is PersonalMacSessionState.Online,
                        PersonalMacSessionState.Unpaired -> Unit
                    }
                }
            }
        }

        // The system's Back closes what stands over a tab, then goes to the first tab, and only from
        // there leaves the app. An open conversation answers Back itself, and comes first.
        BackHandler(
            enabled = activeDest != WorkspacePrimaryDestination.CONVERSATIONS || desktopViewerOpen ||
                (directoryRequested && selectedConversationId == null),
        ) {
            when {
                activeDest != WorkspacePrimaryDestination.CONVERSATIONS -> activeDest = WorkspacePrimaryDestination.CONVERSATIONS
                desktopViewerOpen -> desktopViewerOpen = false
                else -> directoryRequested = false
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            when (activeDest) {
                WorkspacePrimaryDestination.CONVERSATIONS -> {
                    when {
                        desktopViewerOpen -> {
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
                                    Text(
                                        stringResource(R.string.shell_desktop_live_title),
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.weight(1f),
                                    )
                                    OutlinedButton(onClick = { desktopViewerOpen = false }) {
                                        Text(stringResource(R.string.shell_close))
                                    }
                                }
                                ReadOnlyDesktopVncSection(
                                    connectionId = connectionId,
                                    isOnline = isOnline,
                                    coordinator = desktopCoordinator,
                                    onAccessRemoved = { accessRemoved() },
                                    preferredAgentId = desktopViewerAgentId,
                                )
                            }
                        }

                        // The conversation directory (全部对话), or an open conversation over it.
                        selectedConversationId != null || directoryRequested -> {
                            destinationStateHolder.SaveableStateProvider(
                                conversationComposerSaveableStateKey(connectionId, selectedConversationId),
                            ) {
                                ConversationsSection(
                                    firstReply = firstReply,
                                    connectionId = connectionId,
                                    isOnline = isOnline,
                                    coordinator = conversationCoordinator,
                                    lightManagementCoordinator = lightManagementCoordinator,
                                    isOrganisation = installation is InstallationContext.Organisation,
                                    enableOrganisationStreamRecovery = !isPersonalMac,
                                    personalSession = (installation as? InstallationContext.PersonalMac)?.state as? PersonalMacSessionState.Online,
                                    directoryRefreshRevision = if (installation is InstallationContext.PersonalMac) null else conversationDirectoryRevision,
                                    selectedConversationId = selectedConversationId,
                                    sidechatParent = sidechatParent.takeIf { selectedConversationId == sidechatId },
                                    onCloseDirectory = { directoryRequested = false },
                                    onOpenSidechat = { main, child ->
                                        sidechatId = child
                                        sidechatParent = main
                                        openConversation(child, ConversationSelection.Origin.LIST, scrollToLatest = true)
                                    },
                                    onSelectConversationId = { conversationIdToOpen, scrollToLatest ->
                                        if (conversationIdToOpen == null) {
                                            // Going back clears the selection: the roster is the first screen again (INV-2760).
                                            selection = null
                                            selectedConversationId = null
                                            scrollToLatestConversationId = null
                                        } else {
                                            openConversation(conversationIdToOpen, ConversationSelection.Origin.LIST, scrollToLatest)
                                        }
                                    },
                                    scrollToLatestOnOpen = selectedConversationId != null &&
                                        selectedConversationId == scrollToLatestConversationId,
                                    onConsumedScrollToLatest = { scrollToLatestConversationId = null },
                                    pendingQuestions = inboxItems.filterIsInstance<InboxDecisionItem.Question>(),
                                    // INV-2761: the whole inbox, so a conversation's dock can answer what waits in it.
                                    inboxItems = inboxItems,
                                    inboxCoordinator = inboxCoordinator,
                                    onInboxItemsChanged = { inboxItems = it },
                                    composerAttachmentDrafts = composerAttachmentDrafts,
                                    onOpenQuestionInbox = { itemId ->
                                        highlightedInboxId = itemId
                                        segment = MattersSegment.NEEDS_YOU
                                        activeDest = WorkspacePrimaryDestination.MATTERS
                                    },
                                    onOpenDeliverableId = { delivId ->
                                        selectedConversationId = null
                                        requestedDeliverableId = delivId
                                        segment = MattersSegment.BOARD_DELIVERABLES
                                        activeDest = WorkspacePrimaryDestination.MATTERS
                                    },
                                    onAccessRemoved = onPaneAccessRemoved,
                                    onReconnect = onPaneReconnect,
                                    approvalRecovery = approvalRecovery,
                                    onAttachmentSignIn = if (installation is InstallationContext.Organisation) {
                                        store.findById(connectionId)?.serverOriginOrRelayUrl?.let { origin ->
                                            { onMeOrganisationSignInAgain(origin) }
                                        }
                                    } else null,
                                    // The desktop watches over this tab; an agent with one shows the icon (INV-2760).
                                    onOpenDesktop = { agentId ->
                                        desktopViewerAgentId = agentId
                                        desktopViewerOpen = true
                                    },
                                    // INV-2760: the roster opens the same new-conversation flow, an agent chosen.
                                    newConversationForAgentId = newConversationForAgentId,
                                    onConsumeNewConversationRequest = { newConversationForAgentId = null },
                                    dockCardUpRequestId = dockCardUpRequest,
                                    onConsumeDockCardUpRequest = { dockCardUpRequest = 0 },
                                    dockCardUpInboxId = dockCardUpInboxId,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }

                        else -> {
                            RosterScreen(
                                rows = rosterFilteredRows,
                                teams = rosterTeams,
                                emptyMessage = rosterRead.emptyMessage(installation is InstallationContext.PersonalMac),
                                onRetryRoster = if (rosterRead == RosterRead.FAILED) ({ rosterRevision += 1 }) else null,
                                waitingLevelByAgent = waitingLevelByAgent,
                                totals = needsYouTotals,
                                installationCount = projections.size,
                                selectedTeam = rosterTeamFilter,
                                onSelectTeam = { rosterTeamFilter = it },
                                onOpenAgent = { row -> openAgentFromRoster(row) },
                                notice = rosterNotice,
                                // A row of this installation's opens here; another installation's goes by the shell.
                                onOpenNeedsYouEntry = { entry ->
                                    if (entry.installationId == connectionId) {
                                        applyBoxRowOpen(BoxRowOpen.of(entry))
                                    } else {
                                        onOpenNeedsYouEntry(entry)
                                    }
                                },
                                onOpenAllNeedsYou = {
                                    segment = MattersSegment.NEEDS_YOU
                                    activeDest = WorkspacePrimaryDestination.MATTERS
                                },
                                onOpenAllConversations = { directoryRequested = true },
                                onWatchDesktop = { row ->
                                    desktopViewerAgentId = row.agentId
                                    desktopViewerOpen = true
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }

                WorkspacePrimaryDestination.MATTERS -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .imePadding()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SegmentSelectorRow(
                            selected = segment,
                            onSelect = { focusRoutine = null; segment = it },
                        )
                        BoxStatus(inboxCoordinator.workspace, isOnline, onPaneAccessRemoved)
                        when (segment) {
                            MattersSegment.NEEDS_YOU -> {
                                if (notificationItemUnavailable) {
                                    Text(
                                        stringResource(R.string.inbox_push_item_unavailable),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                // The badge counts every installation, so the page shows every one:
                                // this one's items are answered here, another's open where they wait.
                                val elsewhere = needsYouTotals.entries.filter { it.installationId != connectionId }
                                NeedsYouInboxSection(
                                    approvalRecovery = approvalRecovery,
                                    items = inboxItems,
                                    waitsElsewhere = elsewhere.isNotEmpty(),
                                    reconnectInboxRead = reconnectInboxRead,
                                    isOnline = isOnline,
                                    pendingOfflineActions = if (installation is InstallationContext.PersonalMac) {
                                        installation.pendingOfflineActions
                                    } else {
                                        0
                                    },
                                    coordinator = inboxCoordinator,
                                    reviewOrganisationOrigin = (installation as? InstallationContext.Organisation)
                                        ?.let { store.findById(connectionId)?.serverOriginOrRelayUrl },
                                    highlightedInboxId = highlightedInboxId,
                                    onRoutine = { focusRoutine = it; segment = MattersSegment.ROUTINES },
                                    onClearHighlightedInboxId = { highlightedInboxId = null },
                                    onItemsChanged = { inboxItems = it },
                                    onAccessRemoved = onPaneAccessRemoved,
                                    // INV-2762: a row opens where the thing waits — the conversation
                                    // its card stands on, or the task's detail over this pane.
                                    mainConversationOf = { agentId ->
                                        Roster.mainConversationOf(rosterConversations, agentId)?.id
                                    },
                                    onOpenLanding = { landing ->
                                        when (landing) {
                                            is InboxLanding.Conversation ->
                                                applyBoxRowOpen(
                                                    BoxRowOpen.InConversation(connectionId, landing.inboxId, landing.conversationId),
                                                )
                                            is InboxLanding.TaskDetail -> {
                                                taskDetailReadOnly = landing.readOnly
                                                taskDetailWorkId = landing.workId
                                            }
                                            is InboxLanding.InPlace -> Unit
                                        }
                                    },

                                    onRefreshed = {
                                        notificationItemUnavailable = false
                                        onInboxRead()
                                    },
                                )
                                NeedsYouElsewhereSection(entries = elsewhere, onOpenEntry = onOpenNeedsYouEntry)
                            }

                            MattersSegment.BOARD_DELIVERABLES -> {
                                if (notificationWorkUnavailable) {
                                    Text(
                                        stringResource(R.string.board_push_task_unavailable),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                WorkBoardAndDeliverablesSection(
                                    connectionId = connectionId,
                                    isOnline = isOnline,
                                    coordinator = conversationCoordinator,
                                    requestedDeliverableId = requestedDeliverableId,
                                    onConsumeRequestedDeliverableId = { requestedDeliverableId = null },
                                    onJumpToConversation = { convId ->
                                        openConversation(convId, ConversationSelection.Origin.BOARD)
                                        activeDest = WorkspacePrimaryDestination.CONVERSATIONS
                                    },
                                    onAccessRemoved = onPaneAccessRemoved,
                                    // INV-2762: the list above the board and the detail its rows
                                    // and cards open.
                                    taskListRevision = taskListRevision + remoteRevision,
                                    onOpenTaskDetail = { taskDetailReadOnly = false; taskDetailWorkId = it },
                                )
                            }

                            MattersSegment.ROUTINES -> {
                                RoutineLightManagementSection(
                                    connectionId = connectionId,
                                    isOnline = isOnline,
                                    coordinator = lightManagementCoordinator,
                                    workspace = inboxCoordinator.workspace,
                                    focusId = focusRoutine,
                                    onFocusConsumed = { focusRoutine = null },
                                    openChat = {
                                        openConversation(it, ConversationSelection.Origin.BOARD)
                                        activeDest = WorkspacePrimaryDestination.CONVERSATIONS
                                    },
                                    onAccessRemoved = onPaneAccessRemoved,
                                )
                            }
                        }
                    }
                }

                WorkspacePrimaryDestination.ME -> {
                    // The 「我」 tab, one screen for both installation kinds (INV-2763); the
                    // unpairing's confirmation stays the pane's own dialog.
                    MeScreen(
                        serverCheck = { ServerPushCheck(inboxCoordinator.workspace, onPaneAccessRemoved) },
                        installationId = connectionId,
                        store = store,
                        projections = projections,
                        installation = installation,
                        pushSyncCoordinator = pushSyncCoordinator,
                        macStateFor = macStateFor,
                        appearance = appearanceState,
                        appLock = appLock,
                        connectionFailure = orgConnectionFailure,
                        quietHoursSync = quietHoursSync,
                        onAddPersonalPairing = onMeAddPersonalPairing,
                        onAddOrganisation = onMeAddOrganisation,
                        onOrganisationSignInAgain = onMeOrganisationSignInAgain,
                        onRemoveOrganisation = onMeRemoveOrganisation,
                        onRemovePersonalMac = { personalId ->
                            if (personalId == connectionId) {
                                confirmUnpair = true
                            } else {
                                onMeRemovePersonalMac(personalId)
                            }
                        },
                        onSwitch = onMeSwitch,
                        onReconnect = onPaneReconnect,
                        onSyncOrganisation = { scope.launch { refreshOrganisation() } },
                        organisationDevices = devices,
                        onRevokeOrganisationDevice = onMeRevokeOrganisationDevice,
                    )
                }
            }
        }

        if (!inImmersiveChat) {
            WorkspaceBottomNavigationBar(
                selectedDestination = activeDest,
                // The badge adds every reachable installation's share up (INV-2760); see needsYouTotals.
                needsYouCount = needsYouTotals.count,
                onSelectDestination = { dest ->
                    // The matters tab lands on 需要你 while something waits; otherwise on the segment last used (INV-2760).
                    if (dest == WorkspacePrimaryDestination.MATTERS && needsYouTotals.count > 0) {
                        segment = MattersSegment.NEEDS_YOU
                    }
                    activeDest = dest
                },
            )
        }
    }
}

@Composable
internal fun SegmentSelectorRow(
    selected: MattersSegment,
    onSelect: (MattersSegment) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (mode in MattersSegment.entries) {
            FilterChip(
                selected = selected == mode,
                onClick = { onSelect(mode) },
                label = { Text(stringResource(mode.label), maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("matters-segment-${mode.tag}"),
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
                text = LocalFormats.conversationMoment(LocalContext.current, lastSeenAt)?.let {
                    stringResource(R.string.shell_mac_asleep_title, it)
                } ?: stringResource(R.string.shell_mac_asleep),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            Text(
                text = stringResource(R.string.shell_mac_asleep_body, reason),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            OutlinedButton(onClick = onRetryWakeConnect) {
                Text(stringResource(R.string.shell_check_wake))
            }
        }
    }
}
