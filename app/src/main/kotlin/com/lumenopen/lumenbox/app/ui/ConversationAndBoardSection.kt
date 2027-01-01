package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.app.health.End
import com.lumenopen.lumenbox.app.health.Event
import com.lumenopen.lumenbox.app.health.FirstReply
import com.lumenopen.lumenbox.app.health.journeyEnd
import com.lumenopen.lumenbox.app.health.startJourney
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.foundation.layout.size
import androidx.compose.ui.focus.onFocusChanged
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import com.lumenopen.lumenbox.app.MainActivity
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.sync.OutboundSyncWorker
import com.lumenopen.lumenbox.app.words.displayPrompt
import com.lumenopen.lumenbox.app.words.failureText
import com.lumenopen.lumenbox.app.words.label
import com.lumenopen.lumenbox.app.words.text
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.conversation.WaitKind
import com.lumenopen.lumenbox.conversation.WorkFilter
import com.lumenopen.lumenbox.conversation.WorkList
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.conversation.ConversationBoardException
import com.lumenopen.lumenbox.conversation.PendingMessageDelivery
import com.lumenopen.lumenbox.conversation.PendingUploadProblem
import com.lumenopen.lumenbox.conversation.LightManagementException
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.conversation.AgentWork
import com.lumenopen.lumenbox.generated.models.MessageFileReference
import com.lumenopen.lumenbox.conversation.AttachmentSummary
import com.lumenopen.lumenbox.conversation.AttachmentMediaKind
import com.lumenopen.lumenbox.conversation.BoardSnapshot
import com.lumenopen.lumenbox.conversation.ChatScrollAnchorMachine
import com.lumenopen.lumenbox.conversation.ChatScrollAnchorState
import com.lumenopen.lumenbox.conversation.CodeTokenKind
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ComposerLexicalTriggerParser
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.ConversationHapticMoment
import com.lumenopen.lumenbox.conversation.ConversationHapticTriggerDetector
import com.lumenopen.lumenbox.conversation.ConversationKeywordSearch
import com.lumenopen.lumenbox.conversation.ConversationNoiseReducer
import com.lumenopen.lumenbox.conversation.ConversationQuestionInboxLinker
import com.lumenopen.lumenbox.conversation.ConversationNotFoundException
import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.conversation.ConversationCreationUndelivered
import com.lumenopen.lumenbox.conversation.ConversationStartMode
import com.lumenopen.lumenbox.conversation.DeliverableMetadata
import com.lumenopen.lumenbox.conversation.DeliverablePreviewTicket
import com.lumenopen.lumenbox.conversation.HapticObservationSnapshot
import com.lumenopen.lumenbox.conversation.HonestWorkingIndicatorState
import com.lumenopen.lumenbox.conversation.HonestWorkingPhase
import com.lumenopen.lumenbox.conversation.DefaultStarterTemplates
import com.lumenopen.lumenbox.conversation.HonestWorkingStateMachine
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.conversation.LiveTurnDraft
import com.lumenopen.lumenbox.conversation.LocalUploadAttachment
import com.lumenopen.lumenbox.conversation.MarkdownBlock
import com.lumenopen.lumenbox.conversation.MarkdownBlockParser
import com.lumenopen.lumenbox.conversation.MessageRole
import com.lumenopen.lumenbox.conversation.UndeliveredConversation
import com.lumenopen.lumenbox.conversation.ProcessDisclosurePill
import com.lumenopen.lumenbox.conversation.ShowUiEvent
import com.lumenopen.lumenbox.conversation.cardReceipts
import com.lumenopen.lumenbox.conversation.SlashSkillSummary
import com.lumenopen.lumenbox.conversation.StarterTemplateSummary
import com.lumenopen.lumenbox.conversation.statusLine
import com.lumenopen.lumenbox.conversation.ToolRunStatus
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import com.lumenopen.lumenbox.conversation.ToolTimelineEntry
import com.lumenopen.lumenbox.conversation.VirtualizedChatTimelineItem
import com.lumenopen.lumenbox.conversation.WorkItemSummary
import com.lumenopen.lumenbox.conversation.WorkListRead
import com.lumenopen.lumenbox.generated.models.WorkPageCounts
import com.lumenopen.lumenbox.inbox.NeedDock
import com.lumenopen.lumenbox.inbox.NeedDockLayout
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class ConversationComposerAttachmentDrafts(
    private val installationId: String,
    /** The conversations whose composer holds words, kept apart so that it outlives the activity as they do. */
    private val written: MutableSet<String> = hashSetOf(),
) {
    /** And those with files in it, which go with the activity. */
    private val withFiles = hashSetOf<String>()

    /** How many conversations hold something not sent. */
    val count: Int get() = (written + withFiles).size

    fun keep(conversationId: String, words: Boolean, files: Boolean) {
        if (words) written += conversationId else written -= conversationId
        if (files) withFiles += conversationId else withFiles -= conversationId
    }

    val editingRefusals = mutableMapOf<String, String>()
    private val attachmentsByConversation =
        mutableMapOf<Pair<String, String>, MutableState<List<LocalUploadAttachment>>>()

    fun forConversation(conversationId: String): MutableState<List<LocalUploadAttachment>> =
        attachmentsByConversation.getOrPut(installationId to conversationId) { mutableStateOf(emptyList()) }
}

internal fun conversationComposerSaveableStateKey(installationId: String, conversationId: String?): String =
    buildString {
        append("conversation-composer:")
        append(installationId.length)
        append(':')
        append(installationId)
        append(':')
        if (conversationId == null) {
            append(-1)
        } else {
            append(conversationId.length)
            append(':')
            append(conversationId)
        }
    }

internal data class DirectoryFeedback(val message: String, val draftKey: String? = null) {
    fun visibleMessage(drafts: List<UndeliveredConversation>): String? =
        message.takeIf { draftKey == null || drafts.any { it.key == draftKey } }
}

/**
 * Virtualized conversation directory (`LazyColumn`) + dedicated full-screen immersive conversation
 * screen (`INV-2257`, `INV-2271`).
 *
 * - Virtualized `LazyColumn` with stable `key` and `contentType`, fixed-aspect-ratio placeholders,
 *   and smart auto-follow that pauses when the user scrolls up to inspect history.
 * - Single-line progressive-disclosure capsule (`ProcessDisclosurePill`) collapsing `thinking`
 *   and consecutive tool runs by default, expanding on tap.
 * - Syntax-highlighted monospace code blocks with horizontal scroll and one-tap copy + haptics.
 * - Honest working indicator gated on `isHostReachable && isTurnRunning` with instant offline
 *   cut-off and `2.5s` completion hold, plus in-conversation keyword search.
 */
@Composable
internal fun ConversationsSection(
    connectionId: String,
    isOnline: Boolean,
    coordinator: ConversationAndBoardCoordinator,
    lightManagementCoordinator: LightManagementCoordinator? = null,
    selectedConversationId: String?,
    onSelectConversationId: (String?, Boolean) -> Unit,
    onCloseDirectory: (() -> Unit)? = null,
    sidechatParent: String? = null,
    onOpenSidechat: (String, String) -> Unit = { _, child -> onSelectConversationId(child, true) },
    pendingQuestions: List<InboxDecisionItem.Question>,
    composerAttachmentDrafts: ConversationComposerAttachmentDrafts,
    onOpenQuestionInbox: (String?) -> Unit,
    onOpenDeliverableId: (String) -> Unit,
    // INV-2760: the live desktop watches over this tab; the open conversation offers the icon and
    // names its own agent, so the viewer watches that agent's desktop and not another's.
    onOpenDesktop: (agentId: String?) -> Unit = {},
    // INV-2761: the whole inbox, so a conversation's dock can answer what waits in it.
    inboxItems: List<InboxDecisionItem> = emptyList(),
    inboxCoordinator: NeedsYouInboxCoordinator? = null,
    onInboxItemsChanged: (List<InboxDecisionItem>) -> Unit = {},
    onAccessRemoved: (() -> Unit)? = null,
    onReconnect: () -> Unit,
    onAttachmentSignIn: (() -> Unit)? = null,
    approvalRecovery: ApprovalRecovery? = null,
    modifier: Modifier = Modifier,
    isOrganisation: Boolean = false,
    enableOrganisationStreamRecovery: Boolean = false,
    personalSession: PersonalMacSessionState.Online? = null,
    directoryRefreshRevision: Int? = null,
    // INV-2760: the roster opens the same new-conversation flow with an agent already chosen.
    newConversationForAgentId: String? = null,
    onConsumeNewConversationRequest: () -> Unit = {},
    // INV-2760: a row of the needs-you box opened the conversation; its dock's card is raised once,
    // for the thing whose row it was.
    dockCardUpRequestId: Int = 0,
    onConsumeDockCardUpRequest: () -> Unit = {},
    dockCardUpInboxId: String? = null,
    scrollToLatestOnOpen: Boolean = false,
    onConsumedScrollToLatest: () -> Unit = {},
    firstReply: FirstReply = remember(connectionId) { FirstReply() },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val liveTurnsMap by coordinator.liveTurns.collectAsState()
    val actionFailedMessage = stringResource(R.string.conversation_action_failed)
    val createFailedMessage = stringResource(R.string.conversation_create_failed)
    val createFailedDraftMessage = stringResource(R.string.conversation_create_failed_draft)

    var conversations by remember(connectionId) {
        mutableStateOf(coordinator.readCachedConversations())
    }
    var agents by remember(connectionId) {
        mutableStateOf(lightManagementCoordinator?.readCachedAgents().orEmpty())
    }
    var templates by remember(connectionId) {
        mutableStateOf(lightManagementCoordinator?.readCachedTemplates() ?: DefaultStarterTemplates.items)
    }
    var showNewConversationSheet by remember(connectionId) { mutableStateOf(false) }
    var creatingConversation by remember(connectionId) { mutableStateOf(false) }
    var createConversationError by remember(connectionId) { mutableStateOf<String?>(null) }
    var messages by remember(connectionId, selectedConversationId) {
        mutableStateOf(
            if (selectedConversationId != null) coordinator.readCachedMessages(selectedConversationId)
            else emptyList()
        )
    }
    var feedback by remember(connectionId, selectedConversationId) { mutableStateOf<String?>(null) }
    // WorkManager would not take the asking to carry what was saved (`INV-2955`): said while it stands,
    // and no more once an asking is taken.
    var outboxNotCarried by remember(connectionId, selectedConversationId) { mutableStateOf(false) }
    // Every asking of the outbox goes by this: what is said after it is one rule's (`INV-2964`).
    suspend fun carryOutboxNow(somethingToCarry: Boolean) {
        outboxNotCarried = outboxNotCarriedAfter(OutboundSyncWorker.carryOutbox(context, connectionId), somethingToCarry, outboxNotCarried)
    }
    val carryOutbox: () -> Unit = {
        scope.launch { carryOutboxNow(somethingToCarry = true) }
    }
    var directoryLoad by remember(connectionId, isOnline) {
        mutableStateOf(if (isOnline) ConversationLoad.Loading else ConversationLoad.Offline)
    }
    var timelineLoad by remember(connectionId, selectedConversationId, isOnline, personalSession) {
        mutableStateOf(if (isOnline) ConversationLoad.Loading else ConversationLoad.Offline)
    }
    var directoryAttempt by remember(connectionId) { mutableIntStateOf(0) }
    var timelineAttempt by remember(connectionId, selectedConversationId) { mutableIntStateOf(0) }
    var supportsSidechat by remember(connectionId) {
        mutableStateOf(lightManagementCoordinator?.canStartSidechat() == true)
    }
    var conversationStartMode by remember(connectionId) {
        mutableStateOf(lightManagementCoordinator?.conversationStartMode() ?: ConversationStartMode.UNAVAILABLE)
    }
    val canCreate = conversationStartMode != ConversationStartMode.UNAVAILABLE
    val startsInMainConversation = conversationStartMode == ConversationStartMode.SEND_TO_AGENT
    var undeliveredConversations by remember(connectionId) {
        mutableStateOf(lightManagementCoordinator?.undeliveredConversations().orEmpty())
    }

    val workAgentId = conversations.firstOrNull { it.id == selectedConversationId }?.agentId
    var agentRead by remember(connectionId, workAgentId) {
        mutableStateOf(WorkListRead(emptyList(), complete = false))
    }
    val workRevision by coordinator.workRevision.collectAsState()
    var decisionRevision by remember { mutableIntStateOf(0) }
    LaunchedEffect(connectionId, workAgentId, workRevision, decisionRevision, isOnline) {
        val agentId = workAgentId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        // Never combine an old aggregate with changed or offline rows.
        val cached = coordinator.readCachedWorkItems().filter { it.agentId == agentId }
        agentRead = WorkListRead(cached, complete = false)
        if (!isOnline) return@LaunchedEffect
        val read = try {
            coordinator.readAllWorkItems(agentId = agentId, includeCounts = true)
        } catch (err: CancellationException) {
            throw err
        } catch (err: Exception) {
            if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) onAccessRemoved?.invoke()
            return@LaunchedEffect
        }
        if (read.complete || read.items.isNotEmpty()) {
            agentRead = read.copy(items = read.items.filter { it.agentId == agentId })
        }
    }

    val deliveryRevision = remember(lightManagementCoordinator) {
        lightManagementCoordinator?.conversationDeliveryRevision
    }?.collectAsState()?.value
    LaunchedEffect(connectionId, directoryRefreshRevision, deliveryRevision) {
        if (directoryRefreshRevision != null || deliveryRevision != null) {
            undeliveredConversations = lightManagementCoordinator?.undeliveredConversations().orEmpty()
            conversations = coordinator.readCachedConversations()
        }
    }

    LaunchedEffect(connectionId, isOnline, directoryAttempt) {
        conversations = coordinator.readCachedConversations()
        lightManagementCoordinator?.let { lm ->
            agents = lm.readCachedAgents()
            templates = lm.readCachedTemplates()
        }
        if (isOnline) {
            directoryLoad = ConversationLoad.Loading
            runCatching {
                lightManagementCoordinator?.let { manager ->
                    try {
                        manager.refreshConversationCreationSupport()
                        supportsSidechat = manager.canStartSidechat()
                    } catch (err: Exception) {
                        if (err is CancellationException || err is ApiEnvelopeException && err.envelope.isAccessRemoved) throw err
                    }
                }
                lightManagementCoordinator?.flushPendingConversationCreations()
                coordinator.flushPendingConversationsQueue()
                coordinator.syncDurableChanges()
                // The outbox is sent straight from here, so what the notice was said of is gone — unless
                // a prompt, a draft or a card's action is still waiting there (`INV-2964`).
                outboxNotCarried = outboxNotCarried &&
                    (coordinator.hasAutomaticallyRetriablePrompts() || lightManagementCoordinator?.hasAutomaticallyRetriableConversationDrafts() == true ||
                        coordinator.hasQueuedCardActions())
                conversations = coordinator.refreshConversations(requireConnection = true)
                directoryLoad = ConversationLoad.Loaded
                lightManagementCoordinator?.let { lm ->
                    agents = runCatching { lm.refreshAgents() }.getOrDefault(agents)
                    templates = runCatching { lm.refreshTemplates() }.getOrDefault(templates)
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                    onAccessRemoved?.invoke()
                } else {
                    directoryLoad = ConversationLoad.Failed
                }
            }
        }
        conversationStartMode = lightManagementCoordinator?.conversationStartMode() ?: ConversationStartMode.UNAVAILABLE
        undeliveredConversations = lightManagementCoordinator?.undeliveredConversations().orEmpty()
    }

    // A relay upgrade stays online, but the stream belongs to the old mux. Refresh and
    // resubscribe without restarting the directory effect that flushes the outbox.
    LaunchedEffect(connectionId, selectedConversationId, isOnline, personalSession, timelineAttempt, enableOrganisationStreamRecovery) {
        val convId = selectedConversationId ?: return@LaunchedEffect
        messages = coordinator.readCachedMessages(convId)
        if (coordinator.isLegacyConversationPending(convId)) {
            timelineLoad = ConversationLoad.Loaded
            return@LaunchedEffect
        }
        if (!isOnline) return@LaunchedEffect
        timelineLoad = ConversationLoad.Loading

        runCatching {
            messages = coordinator.refreshConversationMessages(convId, requireConnection = true)
            timelineLoad = ConversationLoad.Loaded
        }.onFailure { err ->
            if (err is CancellationException) throw err
            if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                onAccessRemoved?.invoke()
            } else {
                timelineLoad = if (err is ConversationNotFoundException) ConversationLoad.Missing else ConversationLoad.Failed
            }
            return@LaunchedEffect
        }

        runCatching {
            if (enableOrganisationStreamRecovery) {
                coordinator.collectOrganisationConversationStreamWithRecovery(convId) {
                    messages = coordinator.readCachedMessages(convId)
                    conversations = coordinator.readCachedConversations()
                }
            } else {
                coordinator.collectConversationStream(convId) {
                    messages = coordinator.readCachedMessages(convId)
                    conversations = coordinator.readCachedConversations()
                }
            }
            timelineLoad = ConversationLoad.StreamDisconnected
        }.onFailure { err ->
            if (err is CancellationException) throw err
            if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                onAccessRemoved?.invoke()
            } else {
                timelineLoad = if (err is ConversationNotFoundException) ConversationLoad.Missing else ConversationLoad.StreamDisconnected
            }
        }
    }

    // INV-2760: asked for from the roster, the sheet opens with that agent chosen. The request is
    // consumed when the sheet goes away, so the chosen agent is still known while it stands.
    LaunchedEffect(newConversationForAgentId) {
        if (newConversationForAgentId != null && lightManagementCoordinator != null && selectedConversationId == null) {
            showNewConversationSheet = true
        }
    }

    val ownershipKeys = arrayOf(connectionId, isOrganisation, isOnline, directoryRefreshRevision, directoryAttempt, selectedConversationId, showNewConversationSheet)
    var heldBoxIds by remember(*ownershipKeys) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(*ownershipKeys) {
        if (isOrganisation && isOnline && lightManagementCoordinator != null) {
            try {
                heldBoxIds = lightManagementCoordinator.readHeldBoxIds()
            } catch (err: Exception) {
                if (err is CancellationException) throw err
                if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) onAccessRemoved?.invoke()
            }
        }
    }
    val ownBoxAgentIds = agents.mapNotNullTo(mutableSetOf()) { agent ->
        agent.id.takeIf { agent.boxId?.let(heldBoxIds::contains) == true }
    }

    if (selectedConversationId == null) {
        var directoryFeedback by remember(connectionId) { mutableStateOf<DirectoryFeedback?>(null) }
        fun newThread(agentId: String) = !startsInMainConversation ||
            conversations.none { it.agentId == agentId && it.kind == "main" }

        ConversationDirectoryScreen(
            conversations = conversations,
            onBack = onCloseDirectory,
            isHostReachable = isOnline,
            pendingPromptCount = coordinator.pendingPromptCount() + (lightManagementCoordinator?.pendingCreateConversationCount() ?: 0),
            durableSeq = coordinator.currentDurableSeq(),
            feedback = directoryFeedback?.visibleMessage(undeliveredConversations),
            outboxNotCarried = outboxNotCarried, onCarryOutbox = carryOutbox,
            load = directoryLoad,
            canCreateConversation = canCreate && isOnline,
            startsInMainConversation = startsInMainConversation,
            ownBoxAgentIds = ownBoxAgentIds,
            undeliveredConversations = undeliveredConversations,
            onUndeliveredAction = { key, retry ->
                scope.launch {
                    directoryFeedback = null
                    var opening = false
                    try {
                        if (retry) {
                            lightManagementCoordinator?.retryUndeliveredConversation(
                                key,
                                onRetryPrompt = { agent ->
                                    opening = newThread(agent)
                                    if (opening) firstReply.begin(context.startJourney(Event.FIRST_REPLY))
                                },
                                onOpeningMessage = { if (opening) firstReply.sent(it) },
                            )?.let {
                                if (opening && firstReply.question == null) firstReply.finish(End.UNAVAILABLE)
                                conversations = coordinator.readCachedConversations()
                                onSelectConversationId(it.id, startsInMainConversation)
                            }
                        } else {
                            lightManagementCoordinator?.deleteUndeliveredConversation(key)
                        }
                    } catch (err: Exception) {
                        if (opening) firstReply.finish(err.journeyEnd())
                        if (err is CancellationException) throw err
                        if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) onAccessRemoved?.invoke()
                        else directoryFeedback = DirectoryFeedback(actionFailedMessage, key)
                    } finally {
                        conversationStartMode = lightManagementCoordinator?.conversationStartMode() ?: ConversationStartMode.UNAVAILABLE
                        undeliveredConversations = lightManagementCoordinator?.undeliveredConversations().orEmpty()
                    }
                }
            },
            onStartNewConversation = {
                createConversationError = null
                showNewConversationSheet = true
            },
            onRefresh = {
                directoryFeedback = null
                if (isOnline) directoryAttempt++ else onReconnect()
            },
            onOpenConversation = { convId -> onSelectConversationId(convId, false) },
            modifier = modifier,
        )

        if (showNewConversationSheet && lightManagementCoordinator != null) {
            NewConversationRosterSheet(
                agents = agents,
                templates = templates,
                isHostReachable = isOnline,
                isSubmitting = creatingConversation,
                errorMessage = createConversationError,
                preselectedAgentId = newConversationForAgentId,
                startsInMainConversation = startsInMainConversation,
                isOrganisation = isOrganisation,
                ownBoxAgentIds = ownBoxAgentIds,
                onDismiss = {
                    showNewConversationSheet = false
                    onConsumeNewConversationRequest()
                },
                onCreateRequested = { primaryId, primaryName, participantIds, title, templateId, initialText ->
                    creatingConversation = true
                    createConversationError = null
                    val draftKey = LightManagementCoordinator.newConversationKey()
                    val opening = !initialText.isNullOrBlank() && newThread(primaryId)
                    scope.launch {
                        if (opening) firstReply.begin(context.startJourney(Event.FIRST_REPLY))
                        try {
                            val created = lightManagementCoordinator.createConversation(
                                explicitClientConversationKey = draftKey,
                                primaryAgentId = primaryId,
                                primaryAgentName = primaryName,
                                participantAgentIds = participantIds,
                                title = title,
                                templateId = templateId,
                                initialText = initialText,
                                onOpeningMessage = { if (opening) firstReply.sent(it) },
                            )
                            conversations = coordinator.readCachedConversations()
                            showNewConversationSheet = false
                            onConsumeNewConversationRequest()
                            if (opening && firstReply.question == null) firstReply.finish(End.UNAVAILABLE)
                            onSelectConversationId(created.id, startsInMainConversation)
                        } catch (err: ApiEnvelopeException) {
                            if (opening) firstReply.finish(err.journeyEnd())
                            if (err.envelope.isAccessRemoved) {
                                showNewConversationSheet = false
                                onConsumeNewConversationRequest()
                                onAccessRemoved?.invoke()
                            } else {
                                // The request is spent with the sheet it opened, whatever came of
                                // the creation (INV-2760). Kept, it would open the sheet again on
                                // its own the next time the directory is shown; the draft stays.
                                showNewConversationSheet = false
                                onConsumeNewConversationRequest()
                                val message = if (startsInMainConversation) {
                                    context.getString(R.string.conversation_problem_creation_undelivered)
                                } else {
                                    createFailedDraftMessage
                                }
                                directoryFeedback = DirectoryFeedback(message, draftKey)
                            }
                        } catch (err: Exception) {
                            if (opening) firstReply.finish(err.journeyEnd())
                            if (err is CancellationException) throw err
                            showNewConversationSheet = false
                            onConsumeNewConversationRequest()
                            // Asked for only where there is a draft to carry (`INV-2955`).
                            if (startsInMainConversation && err is ConversationCreationUndelivered &&
                                lightManagementCoordinator.hasAutomaticallyRetriableConversationDrafts()
                            ) carryOutboxNow(somethingToCarry = true)
                            val message = when (err) {
                                is LightManagementException -> err.reason.text(context, err.argument)
                                is OrganisationAuthException -> err.failureText(context)
                                else -> err.message ?: createFailedMessage
                            }
                            directoryFeedback = message?.let {
                                DirectoryFeedback(it, draftKey.takeIf { err is ConversationCreationUndelivered })
                            }
                        } finally {
                            conversationStartMode = lightManagementCoordinator.conversationStartMode()
                            undeliveredConversations = lightManagementCoordinator.undeliveredConversations()
                            creatingConversation = false
                        }
                    }
                },
            )
        }
    } else {
        val summary = conversations.firstOrNull { it.id == selectedConversationId }
        val mainId = sidechatParent ?: summary?.mainConversationId
        val skillAgentId = summary?.agentId
        val languageTag = LocalConfiguration.current.locales[0].toLanguageTag()
        var skills by remember(lightManagementCoordinator, skillAgentId, languageTag, isOnline) {
            mutableStateOf(
                if (!isOnline && skillAgentId != null) {
                    lightManagementCoordinator?.readCachedSkills(skillAgentId, languageTag).orEmpty()
                } else emptyList()
            )
        }
        var skillStatus by remember(lightManagementCoordinator, skillAgentId, languageTag, isOnline, timelineAttempt) {
            mutableStateOf<Int?>(
                when {
                    !isOnline -> R.string.management_skills_offline
                    skillAgentId == null || lightManagementCoordinator == null -> R.string.management_skills_failed
                    else -> R.string.management_skills_loading
                },
            )
        }
        LaunchedEffect(lightManagementCoordinator, skillAgentId, languageTag, isOnline, timelineAttempt) {
            if (!isOnline || skillAgentId == null || lightManagementCoordinator == null) return@LaunchedEffect
            try {
                skills = lightManagementCoordinator.refreshSkills(skillAgentId, languageTag)
                skillStatus = R.string.management_no_skills.takeIf { skills.isEmpty() }
            } catch (err: Exception) {
                if (err is CancellationException) throw err
                skills = emptyList()
                skillStatus = R.string.management_skills_failed
                if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) onAccessRemoved?.invoke()
            }
        }
        val activeLiveTurn = liveTurnsMap[selectedConversationId]
        DisposableEffect(firstReply, selectedConversationId) {
            onDispose {
                if (firstReply.question?.conversation == selectedConversationId) firstReply.finish(End.ABANDONED)
            }
        }
        val streaming = !activeLiveTurn?.responseText.isNullOrBlank()
        LaunchedEffect(messages, firstReply.question, streaming, timelineLoad) {
            val question = firstReply.question ?: return@LaunchedEffect
            if (question.conversation == selectedConversationId) {
                question.result(messages, streaming)?.let(firstReply::finish)
                if (timelineLoad == ConversationLoad.Missing) firstReply.finish(End.UNAVAILABLE)
            }
        }
        val streamTurnRunning by remember(coordinator, selectedConversationId) {
            coordinator.observeTurnRunning(selectedConversationId)
        }.collectAsState(initial = null)
        val otherConversations = conversations.filter { it.agentId == summary?.agentId && it.id != selectedConversationId }
        val acceptedCardActions by coordinator.acceptedCardActions.collectAsState()
        ImmersiveStreamingConversationScreen(
            acceptedCardActions = acceptedCardActions,
            conversationId = selectedConversationId,
            scrollToLatestOnOpen = scrollToLatestOnOpen,
            onConsumedScrollToLatest = onConsumedScrollToLatest,
            composerAttachmentDrafts = composerAttachmentDrafts,
            summary = summary,
            isOrganisation = isOrganisation,
            ownBoxAgentName = agents.firstOrNull { it.id == summary?.agentId && it.id in ownBoxAgentIds }?.name,
            messages = messages,
            pendingQuestions = pendingQuestions,
            liveTurn = activeLiveTurn,
            streamTurnRunning = streamTurnRunning,
            agents = agents,
            templates = templates,
            skills = skills,
            skillStatus = skillStatus.takeIf { skills.isEmpty() },
            isHostReachable = isOnline,
            feedback = feedback,
            outboxNotCarried = outboxNotCarried, onCarryOutbox = carryOutbox,
            load = timelineLoad,
            onRetry = { if (isOnline) timelineAttempt++ else onReconnect() },
            onUndeliveredAction = { clientMessageId, retry ->
                scope.launch {
                    val retried = if (retry) messages.firstOrNull {
                        (it.role as? OpenEnum.Known)?.value == MessageRole.USER
                    }?.takeIf { it.clientMessageId == clientMessageId } else null
                    if (retried != null) firstReply.begin(context.startJourney(Event.FIRST_REPLY))
                    try {
                        if (retry) coordinator.retryUndeliveredMessage(selectedConversationId, clientMessageId)
                        else coordinator.deleteUndeliveredMessage(selectedConversationId, clientMessageId)
                        if (retried != null) firstReply.sent(retried)
                        if (!retry && firstReply.question?.clientId == clientMessageId) firstReply.finish(End.CANCELLED)
                        // Asked for only where something is left that goes by itself (`INV-2955`).
                        if (coordinator.hasAutomaticallyRetriablePrompts()) carryOutboxNow(somethingToCarry = true)
                    } catch (err: Exception) {
                        if (retried != null) firstReply.finish(err.journeyEnd())
                        if (err is CancellationException) throw err
                        if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) onAccessRemoved?.invoke()
                        else feedback = actionFailedMessage
                    } finally {
                        messages = coordinator.readCachedMessages(selectedConversationId)
                    }
                }
            },
            isSidechat = mainId != null,
            onStartSidechat = if (supportsSidechat) {
                { point, text, id -> coordinator.startSidechat(selectedConversationId, point, text, id) }
            } else null,
            onOpenSidechat = { onOpenSidechat(selectedConversationId, it) },
            onBackToList = { onSelectConversationId(mainId, false) },
            onStopTurn = {
                scope.launch {
                    feedback = null
                    runCatching {
                        coordinator.stopConversationTurn(selectedConversationId)
                        firstReply.finish(End.CANCELLED)
                        conversations = coordinator.readCachedConversations()
                    }.onFailure { err ->
                        if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                            onAccessRemoved?.invoke()
                        } else {
                            feedback = when (err) {
                                is ConversationBoardException -> err.reason.text(context)
                                is OrganisationAuthException -> err.failureText(context)
                                else -> err.message
                            }
                        }
                    }
                }
            },
            onCardAction = { cardId, event ->
                scope.launch {
                    feedback = null
                    runCatching {
                        coordinator.submitShowUiCardAction(
                            conversationId = selectedConversationId,
                            cardId = cardId,
                            actionId = event.name,
                            payload = event.context,
                            clientMessageId = event.clientMessageId,
                        )
                    }.onFailure { err ->
                        if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                            onAccessRemoved?.invoke()
                        } else {
                            // The card's action is in the outbox (`INV-2955`).
                            carryOutboxNow(somethingToCarry = true)
                            feedback = err.failureText(context)
                        }
                    }
                }
            },
            onSendPrompt = { promptText, stagedFiles ->
                val replacing = composerAttachmentDrafts.editingRefusals.remove(selectedConversationId)
                scope.launch {
                    val first = timelineLoad == ConversationLoad.Loaded &&
                        messages.none {
                            (it.role as? OpenEnum.Known)?.value == MessageRole.USER &&
                                (replacing == null || it.clientMessageId != replacing)
                        }
                    if (first) firstReply.begin(context.startJourney(Event.FIRST_REPLY))
                    feedback = null
                    try {
                        val sent = coordinator.sendMessageWithAttachments(
                            conversationId = selectedConversationId,
                            text = promptText,
                            attachments = stagedFiles,
                            replacingRefusal = replacing,
                        )
                        if (first) firstReply.sent(sent)
                        messages = coordinator.readCachedMessages(selectedConversationId)
                        // Asked for only where something is left that goes by itself (`INV-2955`).
                        if (coordinator.hasAutomaticallyRetriablePrompts()) carryOutboxNow(somethingToCarry = true)
                    } catch (err: ApiEnvelopeException) {
                        if (first) firstReply.finish(err.journeyEnd())
                        if (err.envelope.isAccessRemoved) {
                            onAccessRemoved?.invoke()
                        } else {
                            messages = coordinator.readCachedMessages(selectedConversationId)
                            feedback = context.getString(R.string.conversation_send_failed, err.envelope.code, err.envelope.error)
                        }
                    } catch (err: Throwable) {
                        if (first) firstReply.finish(err.journeyEnd())
                        // Nothing is said to be saved where nothing was: only where a prompt is left that goes by itself (`INV-2964`).
                        carryOutboxNow(somethingToCarry = coordinator.hasAutomaticallyRetriablePrompts())
                        messages = coordinator.readCachedMessages(selectedConversationId)
                        feedback = when (err) {
                            is ConversationBoardException -> err.reason.text(context)
                            is OrganisationAuthException -> err.failureText(context)
                            else -> err.message
                        }
                    }
                }
            },
            onOpenDeliverableId = onOpenDeliverableId,
            onOpenQuestionInbox = onOpenQuestionInbox,
            canWatchDesktop = agents.firstOrNull { it.id == summary?.agentId }?.hasDesktop == true,
            onOpenDesktop = onOpenDesktop,
            needItems = inboxItems,
            dockCardUpRequestId = dockCardUpRequestId,
            onConsumeDockCardUpRequest = onConsumeDockCardUpRequest,
            dockCardUpInboxId = dockCardUpInboxId,
            inboxCoordinator = inboxCoordinator,
            onInboxItemsChanged = onInboxItemsChanged,
            agentWork = agentRead.items,
            workCounts = agentRead.counts,
            workComplete = agentRead.complete,
            onAgentWorkChanged = { decisionRevision++ },
            otherConversations = otherConversations,
            onSelectConversation = { convId -> onSelectConversationId(convId, false) },
            resolveDeliverablePreview = { delivId, forceRefresh ->
                coordinator.resolveDeliverablePreview(delivId, forceRefresh = forceRefresh)
            },
            conversationCoordinator = coordinator,
            onAccessRemoved = onAccessRemoved,
            onAttachmentSignIn = onAttachmentSignIn,
            approvalRecovery = approvalRecovery,
            onAttachmentReconnect = onReconnect,
            modifier = modifier,
        )
    }
}

@Composable
private fun ConversationLoadStatus(load: ConversationLoad, onRetry: () -> Unit) {
    when (load) {
        ConversationLoad.Loading -> CircularProgressIndicator(modifier = Modifier.padding(12.dp))
        ConversationLoad.Loaded, ConversationLoad.Missing -> Unit
        else -> Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when (load) {
                    ConversationLoad.Failed -> stringResource(R.string.conversation_load_failed)
                    ConversationLoad.StreamDisconnected -> stringResource(R.string.conversation_stream_disconnected)
                    else -> stringResource(R.string.conversation_offline_load)
                },
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.error,
            )
            OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.organisation_discovery_retry)) }
        }
    }
}

@Composable
internal fun ConversationDirectoryScreen(
    conversations: List<ConversationSummary>,
    isHostReachable: Boolean,
    pendingPromptCount: Int,
    durableSeq: Long,
    feedback: String?,
    outboxNotCarried: Boolean = false,
    onCarryOutbox: () -> Unit = {},
    load: ConversationLoad,
    canCreateConversation: Boolean,
    undeliveredConversations: List<UndeliveredConversation>,
    onUndeliveredAction: (String, Boolean) -> Unit,
    onStartNewConversation: () -> Unit,
    onRefresh: () -> Unit,
    onOpenConversation: (String) -> Unit,
    modifier: Modifier = Modifier,
    startsInMainConversation: Boolean = false,
    ownBoxAgentIds: Set<String> = emptySet(),
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val firstDraftKey = undeliveredConversations.firstOrNull()?.key
    LaunchedEffect(firstDraftKey) {
        if (firstDraftKey != null) listState.scrollToItem(0)
    }
    Box(modifier = modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("directory-back")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.conversation_back_to_list))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.conversation_directory_title, conversations.size), style = MaterialTheme.typography.titleLarge)
                Text(
                    statusLine(
                        when {
                            isHostReachable -> stringResource(R.string.conversation_ledger_position, durableSeq)
                            conversations.isEmpty() -> stringResource(R.string.conversation_directory_not_saved)
                            else -> stringResource(R.string.conversation_directory_cached)
                        },
                        if (pendingPromptCount > 0) {
                            pluralStringResource(R.plurals.conversation_pending_sync_count, pendingPromptCount, pendingPromptCount)
                        } else {
                            null
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (isHostReachable && load != ConversationLoad.Failed) {
                OutlinedButton(onClick = onRefresh) {
                    Text(stringResource(R.string.conversation_sync))
                }
            }
        }

        feedback?.let { msg ->
            Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        // What was saved is in the outbox with nothing set to carry it (`INV-2955`): said under whatever
        // else is said, and the asking may be made again.
        if (outboxNotCarried) OutboxNotCarriedNotice(onCarryOutbox)

        if (load != ConversationLoad.Offline) {
            ConversationLoadStatus(load, onRefresh)
        }
        if (load.showsEmpty(conversations.size + undeliveredConversations.size)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.conversation_no_history),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(undeliveredConversations, key = { "undelivered:${it.key}" }) { draft ->
                    Column {
                        Text(draft.text, maxLines = 2)
                        UndeliveredActions(isHostReachable && canCreateConversation) {
                            onUndeliveredAction(draft.key, it)
                        }
                    }
                }
                items(
                    items = conversations,
                    key = { it.id },
                    contentType = { "conversation_summary_row" },
                ) { conv ->
                    val honestRunning = isHostReachable && conv.running
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenConversation(conv.id) },
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    conv.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                if (honestRunning) {
                                    BreathingStatusChip(label = stringResource(R.string.conversation_running_chip))
                                } else if (conv.running && !isHostReachable) {
                                    AssistChip(
                                        onClick = {},
                                        enabled = false,
                                        label = { Text(stringResource(R.string.conversation_disconnected_paused_chip)) },
                                    )
                                }
                            }
                            // `Conversation.kind`: `main` is the agent's own chat, `chat` an outside chat's, `other` another thread.
                            val kindTag = when (conv.kind) {
                                "chat" -> stringResource(R.string.conversation_kind_chat)
                                "other" -> stringResource(R.string.conversation_kind_other)
                                else -> null
                            }
                            val subtitle = statusLine(
                                (conv.agentName ?: conv.agentId).takeUnless { it.isBlank() || it.trim() == conv.title.trim() },
                                kindTag,
                                LocalFormats.conversationMoment(context, conv.updatedAt),
                            )
                            if (subtitle.isNotBlank()) {
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (conv.agentId in ownBoxAgentIds) {
                                Text(
                                    stringResource(R.string.management_agent_in_your_box),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (canCreateConversation) {
        ExtendedFloatingActionButton(
            onClick = onStartNewConversation,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
        ) {
            Text(stringResource(if (startsInMainConversation) R.string.management_send_to_agent else R.string.conversation_new_conversation))
        }
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImmersiveStreamingConversationScreen(
    conversationId: String,
    composerAttachmentDrafts: ConversationComposerAttachmentDrafts,
    summary: ConversationSummary?,
    messages: List<CommittedMessage>,
    pendingQuestions: List<InboxDecisionItem.Question>,
    liveTurn: LiveTurnDraft?,
    agents: List<AgentDesktopSummary>,
    templates: List<StarterTemplateSummary>,
    skills: List<SlashSkillSummary>,
    skillStatus: Int?,
    isHostReachable: Boolean,
    feedback: String?,
    outboxNotCarried: Boolean = false,
    onCarryOutbox: () -> Unit = {},
    load: ConversationLoad,
    onRetry: () -> Unit,
    onUndeliveredAction: (String, Boolean) -> Unit,
    onBackToList: () -> Unit,
    isSidechat: Boolean = false,
    onStartSidechat: (suspend (String, String, String) -> String)? = null,
    onOpenSidechat: (String) -> Unit = {},
    onStopTurn: () -> Unit,
    onCardAction: (cardId: String, event: ShowUiEvent) -> Unit,
    acceptedCardActions: Set<String> = emptySet(),
    onSendPrompt: (text: String, attachments: List<LocalUploadAttachment>) -> Unit,
    onOpenDeliverableId: (String) -> Unit,
    onOpenQuestionInbox: (String?) -> Unit,
    // INV-2760: this agent has a desktop this phone can watch, and the icon opens it over this tab
    // with this agent named.
    canWatchDesktop: Boolean = false,
    onOpenDesktop: (agentId: String?) -> Unit = {},
    // INV-2761: what this conversation stands on — the items that wait in it, this agent's work,
    // its other conversations, and the two reads a card or a task opens.
    needItems: List<InboxDecisionItem> = emptyList(),
    // INV-2760: raised once when a row of the needs-you box opened this conversation, and for
    // that row's own thing when it still stands here.
    dockCardUpRequestId: Int = 0,
    onConsumeDockCardUpRequest: () -> Unit = {},
    dockCardUpInboxId: String? = null,
    inboxCoordinator: NeedsYouInboxCoordinator? = null,
    onInboxItemsChanged: (List<InboxDecisionItem>) -> Unit = {},
    agentWork: List<WorkItemSummary> = emptyList(),
    workCounts: WorkPageCounts? = null,
    workComplete: Boolean = true,
    onAgentWorkChanged: () -> Unit = {},
    otherConversations: List<ConversationSummary> = emptyList(),
    onSelectConversation: (String) -> Unit = {},
    resolveDeliverablePreview: suspend (String, Boolean) -> DeliverablePreviewTicket? = { _, _ -> null },
    // INV-2762: the task's detail reads, decides and reloads over the coordinators themselves.
    conversationCoordinator: ConversationAndBoardCoordinator? = null,
    onAccessRemoved: (() -> Unit)? = null,
    onAttachmentSignIn: (() -> Unit)? = null,
    approvalRecovery: ApprovalRecovery? = null,
    onAttachmentReconnect: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    scrollToLatestOnOpen: Boolean = false,
    onConsumedScrollToLatest: () -> Unit = {},
    isOrganisation: Boolean = false,
    ownBoxAgentName: String? = null,
    streamTurnRunning: Boolean? = null,
) {
    BackHandler(onBack = onBackToList)
    val backLabel = stringResource(if (isSidechat) R.string.sidechat_back else R.string.conversation_back_to_list)

    if (load == ConversationLoad.Missing) {
        Column(
            modifier = modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            Text(stringResource(R.string.conversation_no_longer_exists))
            OutlinedButton(onClick = onBackToList) { Text(backLabel) }
        }
        return
    }

    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    val showingOfflineHistory = load == ConversationLoad.Offline && messages.isNotEmpty()

    // INV-2761: the need dock above the composer, the bar of this agent's unfinished work at the
    // top, a task's detail and a deliverable's preview — all opened from inside the conversation.
    var dockOpened by rememberSaveable(conversationId) { mutableStateOf(false) }
    var pinBarExpanded by rememberSaveable(conversationId) { mutableStateOf(false) }
    var exportOpen by remember(conversationCoordinator, conversationId) { mutableStateOf(false) }
    if (exportOpen && conversationCoordinator != null) {
        androidx.compose.runtime.key(conversationCoordinator, conversationId) {
            MessageExportDialog(conversationId, messages, conversationCoordinator::previewMessageExport) {
                exportOpen = false
            }
        }
    }
    val hasTitleMenu = conversationCoordinator != null || inboxCoordinator != null || canWatchDesktop || otherConversations.isNotEmpty()
    var otherConversationsOpen by remember(conversationId, hasTitleMenu) { mutableStateOf(false) }
    // INV-2762: the task whose detail stands over the conversation — the detail reads, decides and
    // reloads by itself over the coordinators, so only the id is kept here.
    var detailWorkId by remember { mutableStateOf<String?>(null) }
    val previewRequests = remember(conversationId, conversationCoordinator) { PreviewRequests(scope) }
    DisposableEffect(previewRequests) { onDispose { previewRequests.cancel() } }
    var activePreview by remember(previewRequests) { mutableStateOf<DeliverablePreviewTicket?>(null) }
    var previewError by remember(previewRequests) { mutableStateOf<String?>(null) }

    // The answer being typed in the dock's own field, kept here so that putting the card away (the
    // keyboard coming up for the composer, say) does not throw it away with the card.
    var dockAnswerDraft by remember(conversationId) { mutableStateOf("") }
    var dockAnswerItemId by remember(conversationId) { mutableStateOf<String?>(null) }
    var dockAnswerTyping by remember { mutableStateOf(false) }

    val agentId = summary?.agentId
    val dockEntries = remember(needItems, conversationId, agentId) {
        NeedDock.entries(conversationId = conversationId, agentId = agentId, items = needItems)
    }
    // The thing a row asked for by name, while it still stands here; otherwise the first by rank.
    val dockItem = NeedDock.cardOf(conversationId, agentId, needItems, dockCardUpInboxId)
    // A row of the needs-you box opens this conversation with the card up (INV-2760), once:
    // the request is put back to nothing as soon as it has been read.
    LaunchedEffect(dockCardUpRequestId) {
        if (dockCardUpRequestId > 0) {
            if (dockItem != null) dockOpened = true
            onConsumeDockCardUpRequest()
        }
    }
    // An answer belongs to the item it was typed for: another item starts with an empty one.
    LaunchedEffect(dockItem?.id) {
        if (dockAnswerItemId != dockItem?.id) {
            dockAnswerItemId = dockItem?.id
            dockAnswerDraft = ""
        }
    }
    // The keyboard's room comes first: with it up the dock is one line —
    // unless the keyboard is up for the dock's own answer field, which needs its card.
    // Scrolling the stream never moves or resizes the dock — it is pinned above the composer.
    val keyboardUp = WindowInsets.ime.getBottom(density) > 0
    val typingInDock = dockAnswerTyping && dockOpened &&
        (dockItem as? InboxDecisionItem.Question)?.allowFreeText == true
    val dockLayout = NeedDockLayout.resolve(
        waiting = dockEntries.size,
        opened = dockOpened,
        keyboardUp = keyboardUp,
        scrolling = listState.isScrollInProgress,
        typingInDock = typingInDock,
    )
    val unfinishedWork = remember(agentWork) { AgentWork.unfinished(agentWork) }
    val loadAttachmentImage = remember(conversationCoordinator) {
        conversationCoordinator?.let { it::loadAttachmentImage }
    }
    val attachmentPreviews = remember(conversationCoordinator, conversationId, isHostReachable) {
        AttachmentPreviewCache()
    }
    val agentInboxItems = remember(needItems, agentId) {
        if (agentId == null) emptyList() else needItems.filter { it.agentId == agentId }
    }

    fun closePreview() {
        previewRequests.cancel()
        activePreview = null
        previewError = null
    }

    fun recoverAttachmentAccess(err: Throwable) {
        if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
            closePreview()
            onAccessRemoved?.invoke()
        } else if (err.previewNeedsSignIn() && onAttachmentSignIn != null) {
            closePreview()
            onAttachmentSignIn()
        }
    }

    fun openDeliverablePreview(deliverableId: String, forceRefresh: Boolean = false) {
        previewError = null
        previewRequests.open({ resolveDeliverablePreview(deliverableId, forceRefresh) }) { result ->
            val ticket = result.getOrNull()
            if (ticket != null) {
                activePreview = ticket
            } else {
                // Nothing to preview from here (offline, or no reader): the board still opens it.
                try {
                    onOpenDeliverableId(deliverableId)
                } catch (err: Exception) {
                    previewError = err.failureText(context)
                }
            }
        }
    }

    fun openReport(file: AttachmentSummary) {
        val deliverableId = file.deliverableId
        if (!deliverableId.isNullOrBlank()) return openDeliverablePreview(deliverableId)
        previewError = null
        previewRequests.open({
            checkNotNull(conversationCoordinator).resolveAttachmentPreview(conversationId, file)
        }) { result ->
            result.onSuccess { activePreview = it }.onFailure { err ->
                previewError = if (err is ConversationBoardException) err.reason.text(context)
                    else context.getString(R.string.work_detail_preview_unavailable)
                recoverAttachmentAccess(err)
            }
        }
    }

    fun openWorkDetail(workId: String) {
        detailWorkId = workId
    }

    fun closeWorkDetail() {
        detailWorkId = null
    }

    var editor by rememberSaveable(conversationId, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue())
    }
    val inputDraft = editor.text
    fun replaceDraft(text: String, cursor: Int = text.length) {
        editor = TextFieldValue(text, selection = TextRange(cursor))
    }
    var stagedAttachments by remember(conversationId, composerAttachmentDrafts) {
        composerAttachmentDrafts.forConversation(conversationId)
    }
    // Pinyin still being typed is not yet what the person means to say, so it is not sent. An English
    // keyboard marks the word being typed the same way, and that word is: Send must not wait for a space.
    val keyboardLanguage = LocalKeyboardLanguage.current
    // Asked again at every key and at the tap, never remembered from the word's first letter: a keyboard
    // can change its language under a word, and a stale "English" would send pinyin.
    fun wordIsFinished() = editor.composition == null || composedTextIsAsMeant(keyboardLanguage(context))
    fun hasSomethingToSend() = editor.text.isNotBlank() || stagedAttachments.isNotEmpty()
    val wordFinished = remember(editor.text, editor.composition, context) { wordIsFinished() }
    // A refused message opened for editing is counted in the outbox for as long as it is still there.
    val countedThere = composerAttachmentDrafts.editingRefusals[conversationId]
        ?.let { id -> messages.any { it.pendingSend && it.clientMessageId == id } } == true
    val wordsHere = !countedThere && editor.text.isNotBlank()
    val filesHere = !countedThere && stagedAttachments.isNotEmpty()
    SideEffect { composerAttachmentDrafts.keep(conversationId, wordsHere, filesHere) }

    var localPickerError by remember(conversationId) { mutableStateOf<String?>(null) }
    fun editRefused(message: CommittedMessage): (() -> Unit)? {
        val coordinator = conversationCoordinator ?: return null
        val id = message.clientMessageId ?: return null
        val failure = message.pendingDelivery as? PendingMessageDelivery.Failed ?: return null
        if (failure.problem != PendingUploadProblem.REFUSED || inputDraft.isNotEmpty() || stagedAttachments.isNotEmpty()) return null
        return {
            scope.launch {
                val files = try {
                    withContext(Dispatchers.IO) { coordinator.refusedAttachments(conversationId, id) }
                } catch (err: Exception) {
                    if (err is CancellationException) throw err
                    null
                }
                if (files == null) {
                    localPickerError = context.getString(R.string.conversation_upload_source_missing)
                } else if (editor.text.isEmpty() && stagedAttachments.isEmpty()) {
                    replaceDraft(message.text)
                    stagedAttachments = files
                    if (files.isEmpty()) {
                        onUndeliveredAction(id, false)
                    } else {
                        composerAttachmentDrafts.editingRefusals[conversationId] = id
                    }
                }
            }
        }
    }
    // The sentence of a failure about a card the dock left with (INV-2584): the page's to show.
    var goneCardFeedback by remember(conversationId) { mutableStateOf<String?>(null) }
    val microphoneNeededMessage = stringResource(R.string.conversation_microphone_needed)

    // In-conversation keyword search state
    var isSearchOpen by rememberSaveable(conversationId) { mutableStateOf(false) }
    var searchQuery by rememberSaveable(conversationId) { mutableStateOf("") }
    var activeMatchCursor by rememberSaveable(conversationId) { mutableIntStateOf(0) }

    val cardDrafts = remember(composerAttachmentDrafts, conversationId) { mutableMapOf<String, CardDraft>() }
    LaunchedEffect(messages, liveTurn?.cards) {
        val visible = (messages.flatMap { it.cards } + liveTurn?.cards.orEmpty()).associateBy { it.cardId }
        cardDrafts.keys.retainAll(visible.filterValues { !it.closed }.keys)
    }
    val cardHost = CardHost(
        drafts = cardDrafts,
        accepted = acceptedCardActions,
        receipts = remember(messages) { cardReceipts(messages) },
        work = agentWork,
        openWork = { openWorkDetail(it) },
        send = { cardId, event ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onCardAction(cardId, event)
        },
    )

    // Virtualized timeline projection
    val history = remember(messages) {
        ConversationNoiseReducer.projectTimeline(messages, liveTurn = null, isHostReachable = false)
    }
    val reports = remember(messages) { earlierReports(messages) }
    val turns = remember(messages) { processTurns(messages, history) }
    var processChoices by rememberSaveable(conversationId) { mutableStateOf(hashMapOf<String, Boolean>()) }
    val visibleHistory = remember(history, turns, processChoices) {
        visibleTurnItems(history, turns, processChoices)
    }
    val itemCount = history.size + if (liveTurn == null) 0 else 1
    val projectedItems = remember(visibleHistory, liveTurn, isHostReachable) {
        if (liveTurn == null) visibleHistory
        else visibleHistory + ConversationNoiseReducer.projectTimeline(emptyList(), liveTurn, isHostReachable)
    }
    // Don't move the live key to a different row underneath an active drag or fling.
    val settledItems = remember(conversationId) { mutableStateOf(projectedItems) }
    val holdingDraft = listState.isScrollInProgress &&
        settledItems.value.lastOrNull() is VirtualizedChatTimelineItem.LiveStreamingTurnItem
    val timelineItems = if (holdingDraft) settledItems.value else projectedItems
    if (!holdingDraft) SideEffect { settledItems.value = projectedItems }
    val searchMatches = remember(visibleHistory, searchQuery) {
        ConversationKeywordSearch.search(visibleHistory, searchQuery)
    }
    val matchCursor = ConversationKeywordSearch.clampCursor(activeMatchCursor, searchMatches.size)
    LaunchedEffect(searchMatches.size, matchCursor) {
        activeMatchCursor = matchCursor
    }

    // Honest working-state machine (gated on isHostReachable && isTurnRunning + 2.5s completion hold)
    val isTurnRunning = liveTurn?.isRunning ?: streamTurnRunning ?: (summary?.running == true)
    var workingState by remember(conversationId) {
        mutableStateOf(
            HonestWorkingStateMachine.transition(
                previous = HonestWorkingIndicatorState(),
                isHostReachable = isHostReachable,
                isTurnRunning = isTurnRunning,
                nowEpochMillis = System.currentTimeMillis(),
            )
        )
    }

    LaunchedEffect(isHostReachable, isTurnRunning) {
        val now = System.currentTimeMillis()
        val next = HonestWorkingStateMachine.transition(
            previous = workingState,
            isHostReachable = isHostReachable,
            isTurnRunning = isTurnRunning,
            nowEpochMillis = now,
        )
        workingState = next
        val remaining = HonestWorkingStateMachine.remainingHoldMillis(next, now)
        if (remaining > 0L) {
            delay(remaining)
            workingState = HonestWorkingStateMachine.transition(
                previous = workingState,
                isHostReachable = isHostReachable,
                isTurnRunning = isTurnRunning,
                nowEpochMillis = System.currentTimeMillis(),
            )
        }
    }

    // Subtle haptics on first streaming token arrival
    var hapticSnapshot by remember(conversationId) { mutableStateOf(HapticObservationSnapshot()) }
    LaunchedEffect(liveTurn?.turnId, liveTurn?.responseText?.isNotEmpty(), liveTurn?.thinkingText?.isNotEmpty(), liveTurn?.toolCalls?.size, isHostReachable) {
        val (nextSnap, moments) = ConversationHapticTriggerDetector.evaluate(
            previous = hapticSnapshot,
            liveTurn = liveTurn,
            currentInboxCount = hapticSnapshot.inboxCount,
            isHostReachable = isHostReachable,
        )
        hapticSnapshot = nextSnap
        if (ConversationHapticMoment.FIRST_STREAMING_TOKEN in moments) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    // Smart auto-follow scroll anchor state machine
    var returningFromSidechat by rememberSaveable(conversationId) { mutableStateOf(false) }
    var scrollAnchor by remember(conversationId) {
        mutableStateOf(ChatScrollAnchorState(isPinnedToBottom = !returningFromSidechat, lastObservedMessageCount = itemCount))
    }
    var followLatest by remember(conversationId) { mutableStateOf(false) }
    var questionsOpen by remember(conversationId) { mutableStateOf(false) }
    var readingQuestion by rememberSaveable(conversationId) { mutableStateOf(false) }
    val browsingQuestions = questionsOpen || readingQuestion
    val readingAnchor = if (!scrollAnchor.isPinnedToBottom && !isSearchOpen && !browsingQuestions) {
        remember(conversationId) { StreamingReadingAnchor() }
    } else null
    val savedIndex = visibleHistory.lastIndex
    val saved = visibleHistory.lastOrNull() as? VirtualizedChatTimelineItem.CommittedTurnItem
    if (!holdingDraft && readingAnchor != null && saved != null) {
        SideEffect { readingAnchor.prepare(listState, savedIndex, saved.message.text, liveTurn?.responseText) }
    }
    val timelineUserScroll = remember(conversationId, listState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f &&
                    (listState.canScrollForward || (available.y > 0f && listState.canScrollBackward))
                ) {
                    scrollAnchor = ChatScrollAnchorMachine.onViewportPositionChanged(scrollAnchor, false)
                    followLatest = false
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(conversationId, scrollToLatestOnOpen, itemCount, liveTurn?.turnId) {
        if (scrollToLatestOnOpen && timelineItems.isNotEmpty()) {
            readingQuestion = false
            scrollAnchor = ChatScrollAnchorMachine.onUserJumpToBottom(scrollAnchor, itemCount)
            followLatest = true
            listState.requestScrollToItem(timelineItems.lastIndex)
            onConsumedScrollToLatest()
            return@LaunchedEffect
        }
        if (browsingQuestions) {
            // A prepended page isn't unread traffic. LazyColumn keeps the visible key and offset.
            scrollAnchor = scrollAnchor.copy(lastObservedMessageCount = itemCount)
            return@LaunchedEffect
        }
        val (nextAnchor, shouldScroll) = ChatScrollAnchorMachine.onMessageCountUpdated(
            previous = scrollAnchor,
            newMessageCount = itemCount,
        )
        scrollAnchor = nextAnchor
        if (!isSearchOpen && (shouldScroll || (liveTurn != null && nextAnchor.isPinnedToBottom))) {
            followLatest = true
        }
    }

    // Seeing the last item is not enough: one answer can be many screens tall.
    // Follow measured geometry, never a token count or a tool event.
    LaunchedEffect(conversationId, listState, isSearchOpen, browsingQuestions, followLatest) {
        if (isSearchOpen) {
            followLatest = false
            scrollAnchor = ChatScrollAnchorMachine.onViewportPositionChanged(scrollAnchor, false)
            return@LaunchedEffect
        }
        if (browsingQuestions) return@LaunchedEffect
        snapshotFlow {
            if (listState.isScrollInProgress) null else listState.layoutInfo
        }.collect { layout ->
            val tail = layout?.visibleItemsInfo?.lastOrNull() ?: return@collect
            if (!listState.canScrollForward) {
                returningFromSidechat = false
                scrollAnchor = ChatScrollAnchorMachine.onViewportPositionChanged(scrollAnchor, true)
                followLatest = true
            } else if (followLatest) {
                val last = layout.totalItemsCount - 1
                val offset = if (tail.index == last) {
                    (tail.size + layout.afterContentPadding - layout.viewportEndOffset).coerceAtLeast(0)
                } else 0
                listState.requestScrollToItem(last, offset)
            }
        }
    }

    // Voice recorder lifecycle
    var activeRecorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var activeRecordingFile by remember { mutableStateOf<File?>(null) }
    val isRecording = activeRecorder != null

    DisposableEffect(conversationId) {
        onDispose {
            runCatching { activeRecorder?.stop() }
            runCatching { activeRecorder?.release() }
            activeRecorder = null
            activeRecordingFile?.delete()
            activeRecordingFile = null
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                readUriIntoAttachment(context, uri, AttachmentMediaKind.IMAGE)
                    .onSuccess { stagedAttachments = stagedAttachments + it }
                    .onFailure { localPickerError = context.getString(R.string.conversation_read_image_failed, it.message) }
            }
        }
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            scope.launch {
                readUriIntoAttachment(context, uri, null)
                    .onSuccess { stagedAttachments = stagedAttachments + it }
                    .onFailure { localPickerError = context.getString(R.string.conversation_read_file_failed, it.message) }
            }
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            localPickerError = microphoneNeededMessage
        }
    }

    val agentLabel = summary?.agentName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.conversation_role_agent)
    val title = when {
        isSidechat -> stringResource(R.string.sidechat_title)
        else -> summary?.title ?: stringResource(R.string.conversation_untitled, conversationId)
    }
    var sourceId by rememberSaveable(conversationId) { mutableStateOf<String?>(null) }
    var dialogId by rememberSaveable(conversationId) { mutableStateOf("") }
    var sideDraft by rememberSaveable(conversationId) { mutableStateOf("") }
    val source = sourceId?.let { id -> messages.firstOrNull { it.id == id } }
    val canStart = !isSidechat && summary?.canWrite != false && onStartSidechat != null
    if (source != null) key(dialogId) {
        SidechatDialog(
            source = source,
            draft = sideDraft,
            onDraftChanged = { sideDraft = it },
            canStart = canStart,
            online = isHostReachable,
            onSend = { point, text, id ->
                checkNotNull(onStartSidechat)(point, text, id)
            },
            onOpen = {
                sourceId = null
                sideDraft = ""
                returningFromSidechat = true
                onOpenSidechat(it)
            },
            onDismiss = {
                sourceId = null
                sideDraft = ""
            },
            onRefresh = {
                sourceId = null
                onRetry()
            },
            onAccessRemoved = onAccessRemoved,
        )
    }
    ChatSurface(modifier) {
        if (questionsOpen) {
            QuestionDirectory(
                timeline = timelineItems,
                onDismiss = {
                    questionsOpen = false
                    if (listState.canScrollForward) readingQuestion = true
                },
                onJump = { key ->
                    val index = timelineItems.indexOfFirst { it.stableKey == key }
                    if (index >= 0) {
                        readingQuestion = true
                        questionsOpen = false
                        listState.requestScrollToItem(index)
                    }
                },
            )
        }

        var actionsOpen by remember(conversationId) { mutableStateOf(false) }
        var routinesOpen by remember(conversationId, inboxCoordinator) { mutableStateOf(false) }
        if (routinesOpen && inboxCoordinator != null) {
            ConversationRoutines(inboxCoordinator.workspace, summary?.agentId, onAccessRemoved) {
                routinesOpen = false
            }
        }
        var controlsOpen by remember(conversationId, inboxCoordinator) { mutableStateOf(false) }
        if (controlsOpen && inboxCoordinator != null) {
            ConversationControls(inboxCoordinator.workspace, conversationId, summary?.agentId, onAccessRemoved) {
                controlsOpen = false
            }
        }
        // 1. Immersive conversation top header + Honest Working Indicator
        Surface(
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onBackToList) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, backLabel)
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            Column(
                                modifier = Modifier.fillMaxWidth()
                                    .then(if (hasTitleMenu) Modifier.clickable { otherConversationsOpen = true } else Modifier)
                                    .heightIn(min = 48.dp).padding(horizontal = 4.dp),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                        modifier = Modifier.weight(1f, fill = false),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (hasTitleMenu) {
                                        Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(18.dp))
                                    }
                                }
                                HonestWorkingSubtitleRow(agentLabel, workingState, title == agentLabel)
                            }
                            DropdownMenu(
                                expanded = otherConversationsOpen,
                                onDismissRequest = { otherConversationsOpen = false },
                            ) {
                                if (canWatchDesktop) {
                                    DropdownMenuItem(
                                        modifier = Modifier.testTag("conversation-open-desktop"),
                                        text = { Text(stringResource(R.string.desktop_watch_live)) },
                                        onClick = {
                                            otherConversationsOpen = false
                                            onOpenDesktop(agentId)
                                        },
                                    )
                                }
                                if (inboxCoordinator != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.parity_controls)) },
                                        onClick = { otherConversationsOpen = false; controlsOpen = true },
                                    )
                                }
                                if (conversationCoordinator != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.message_export_title)) },
                                        onClick = { otherConversationsOpen = false; exportOpen = true },
                                    )
                                }
                                val agentConversations = if (otherConversations.isEmpty()) {
                                    emptyList()
                                } else {
                                    listOfNotNull(summary) + otherConversations
                                }
                                for (conv in agentConversations) {
                                    DropdownMenuItem(
                                        text = {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    conv.title,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                val kindTag = when (conv.kind) {
                                                    "chat" -> stringResource(R.string.conversation_kind_chat)
                                                    "other" -> stringResource(R.string.conversation_kind_other)
                                                    else -> stringResource(R.string.conversation_kind_main)
                                                }
                                                Text(
                                                    kindTag,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        },
                                        trailingIcon = if (conv.id == conversationId) {
                                            { Text(text = "✓", style = MaterialTheme.typography.titleSmall) }
                                        } else {
                                            null
                                        },
                                        onClick = {
                                            otherConversationsOpen = false
                                            onSelectConversation(conv.id)
                                        },
                                    )
                                }
                            }
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AgentWorkPinBar(
                            counts = workCounts,
                            complete = workComplete,
                            expanded = pinBarExpanded,
                            unfinishedWork = unfinishedWork,
                            inboxItems = agentInboxItems,
                            onToggleExpanded = { pinBarExpanded = !pinBarExpanded },
                            onOpenWork = { openWorkDetail(it) },
                            onOpenInboxItem = { onOpenQuestionInbox(it) },
                            modifier = Modifier.widthIn(max = (LocalConfiguration.current.screenWidthDp * 0.32f).dp),
                        )
                        IconButton(onClick = {
                            followLatest = false
                            questionsOpen = true
                        }) {
                            Icon(Icons.AutoMirrored.Filled.List, stringResource(R.string.conversation_questions))
                        }
                        if (workingState.isBreathingWorking) {
                            TextButton(
                                contentPadding = PaddingValues(horizontal = 4.dp),
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onStopTurn()
                                }
                            ) {
                                Text(stringResource(R.string.conversation_stop), maxLines = 1)
                            }
                        }
                        Box {
                            IconButton(onClick = { actionsOpen = true }) {
                                Icon(Icons.Default.MoreVert, stringResource(R.string.conversation_actions))
                            }
                            DropdownMenu(expanded = actionsOpen, onDismissRequest = { actionsOpen = false }) {
                                if (inboxCoordinator != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.conversation_routines)) },
                                        onClick = { actionsOpen = false; routinesOpen = true },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.parity_controls)) },
                                        onClick = { actionsOpen = false; controlsOpen = true },
                                    )
                                }
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Default.Search, null) },
                                    text = { Text(stringResource(R.string.conversation_search)) },
                                    onClick = { actionsOpen = false; isSearchOpen = true },
                                )
                                if (conversationCoordinator != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.message_export_title)) },
                                        onClick = { actionsOpen = false; exportOpen = true },
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = showingOfflineHistory) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.conversation_offline_banner),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }

                // In-conversation keyword search bar
                AnimatedVisibility(visible = isSearchOpen) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = {
                                searchQuery = it
                                activeMatchCursor = 0
                            },
                            singleLine = true,
                            placeholder = { Text(stringResource(R.string.conversation_search_hint)) },
                            trailingIcon = {
                                IconButton(onClick = { isSearchOpen = false; searchQuery = "" }) {
                                    Icon(Icons.Default.Close, stringResource(R.string.conversation_hide_search))
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (searchQuery.isNotBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (searchMatches.isEmpty()) {
                                        stringResource(R.string.conversation_no_matches)
                                    } else {
                                        pluralStringResource(
                                            R.plurals.conversation_match_count,
                                            searchMatches.size,
                                            searchMatches.size,
                                            matchCursor + 1,
                                        )
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (searchMatches.isNotEmpty()) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        TextButton(
                                            onClick = {
                                                val prevIdx = if (matchCursor > 0) matchCursor - 1 else searchMatches.lastIndex
                                                activeMatchCursor = prevIdx
                                                scope.launch {
                                                    listState.animateScrollToItem(searchMatches[prevIdx].timelineIndex)
                                                }
                                            }
                                        ) {
                                            Text(stringResource(R.string.conversation_previous_match))
                                        }
                                        TextButton(
                                            onClick = {
                                                val nextIdx = (matchCursor + 1) % searchMatches.size
                                                activeMatchCursor = nextIdx
                                                scope.launch {
                                                    listState.animateScrollToItem(searchMatches[nextIdx].timelineIndex)
                                                }
                                            }
                                        ) {
                                            Text(stringResource(R.string.conversation_next_match))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Error feedback banner if any. What was said about a card that left comes first (`INV-2584`).
        val errText = conversationPageError(goneCardFeedback, feedback, localPickerError, previewError)
        if (!errText.isNullOrBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Text(
                    text = errText,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
        // What was saved is in the outbox with nothing set to carry it (`INV-2955`): said under whatever
        // else is said, and the asking may be made again.
        if (outboxNotCarried) OutboxNotCarriedNotice(onCarryOutbox, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))

        if (!showingOfflineHistory) ConversationLoadStatus(load, onRetry)
        // 2. Virtualized LazyColumn Message Stream + Docked "Jump to Bottom" Pill
        val highlightedMessageId = searchMatches.getOrNull(matchCursor)?.messageId
        Column(Modifier.fillMaxWidth().weight(1f)) {
            if (load.showsEmpty(timelineItems.size)) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 12.dp),
                ) {
                    item(key = "empty_starter_templates", contentType = "starter_templates") {
                        EmptyConversationStarterTemplatesView(
                            templates = templates,
                            onSelectTemplate = { tpl ->
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                replaceDraft(tpl.displayPrompt(context))
                            },
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f).nestedScroll(timelineUserScroll).testTag("conversation-timeline"),
                    contentPadding = PaddingValues(
                        start = 16.dp, end = 16.dp, top = 12.dp,
                        bottom = 12.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    itemsIndexed(
                        items = timelineItems,
                        key = { _, item -> item.stableKey },
                        contentType = { _, item -> item.contentType },
                    ) { index, item ->
                        when (item) {
                            is VirtualizedChatTimelineItem.CommittedTurnItem -> {
                                val previous = timelineItems.getOrNull(index - 1) as? VirtualizedChatTimelineItem.CommittedTurnItem
                                ChatTimeSeparator(previous?.message?.createdAt, item.message.createdAt)
                                CommittedMessageBubble(
                                    item = item,
                                    bodyModifier = if (readingAnchor != null && index == savedIndex) {
                                        Modifier.onGloballyPositioned {
                                            readingAnchor.restore(listState, index, it.positionInRoot().y) { delta ->
                                                scope.launch { readingAnchor.compensateAfterGesture(listState, index, delta) }
                                            }
                                        }
                                    } else Modifier,
                                    onSidechat = if (item.message.sidePoint != null &&
                                        (canStart || item.message.sidechats.isNotEmpty())) {
                                        {
                                            dialogId = UUID.randomUUID().toString()
                                            sourceId = item.message.id
                                        }
                                    } else null,
                                    turns = turns,
                                    workspace = inboxCoordinator?.workspace?.takeIf { isHostReachable },
                                    earlierReports = reports[item.message.id].orEmpty(),
                                    processChoices = processChoices,
                                    onProcessChange = {
                                        followLatest = false
                                        scrollAnchor = ChatScrollAnchorMachine.onViewportPositionChanged(scrollAnchor, false)
                                        processChoices = it
                                    },
                                    conversationMessages = messages,
                                    showAttribution = isOrganisation || summary?.kind == "chat" || summary == null,
                                    searchHighlightQuery = searchQuery.trim().takeIf { isSearchOpen && it.isNotEmpty() },
                                    isFocusedSearchMatch = item.message.id == highlightedMessageId,
                                    onCopyCode = { code ->
                                        copyTextToClipboard(context, code)
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    cardHost = cardHost,
                                    onOpenDeliverableId = { delivId -> openDeliverablePreview(delivId) },
                                    onOpenReport = ::openReport,
                                    pendingQuestions = pendingQuestions,
                                    onOpenQuestionInbox = onOpenQuestionInbox,
                                    onUndeliveredAction = item.message.clientMessageId?.let { id ->
                                        { retry -> onUndeliveredAction(id, retry) }
                                    },
                                    onEdit = editRefused(item.message),
                                    isHostReachable = isHostReachable,
                                    loadAttachmentImage = loadAttachmentImage,
                                    onAccessRemoved = onAccessRemoved,
                                    onAttachmentSignIn = onAttachmentSignIn,
                                    onAttachmentReconnect = onAttachmentReconnect,
                                    attachmentPreviews = attachmentPreviews,
                                    agentWork = agentWork,
                                    onOpenWorkId = { workId -> openWorkDetail(workId) },
                                )
                            }

                            is VirtualizedChatTimelineItem.LiveStreamingTurnItem -> {
                                LiveTurnStreamingBubble(
                                    item = item,
                                    bodyModifier = if (readingAnchor != null) Modifier.onGloballyPositioned {
                                        readingAnchor.record(listState, index, item.draft.responseText, it.positionInRoot().y)
                                    } else Modifier,
                                    onCopyCode = { code ->
                                        copyTextToClipboard(context, code)
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    cardHost = cardHost,
                                )
                            }
                        }
                    }
                }
            }

            if ((readingQuestion || scrollAnchor.showJumpToBottomPill) && timelineItems.isNotEmpty()) {
                Button(
                    onClick = {
                        scrollAnchor = ChatScrollAnchorMachine.onUserJumpToBottom(
                            previous = scrollAnchor,
                            currentMessageCount = itemCount,
                        )
                        readingQuestion = false
                        isSearchOpen = false
                        followLatest = true
                    },
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(vertical = 4.dp),
                ) {
                    val unreadCount = if (readingQuestion) 0 else scrollAnchor.unreadCountWhilePaused
                    Text(
                        if (unreadCount > 0) {
                            stringResource(R.string.conversation_jump_to_bottom) + " · " +
                                pluralStringResource(R.plurals.conversation_new_messages, unreadCount, unreadCount)
                        } else {
                            stringResource(R.string.conversation_jump_to_bottom)
                        },
                    )
                }
            }
        }

        // INV-2761: the need dock — what waits in this conversation, above the composer.
        if (inboxCoordinator != null) {
            val notices by inboxCoordinator.approvals.notices.collectAsState()
            notices.values.lastOrNull {
                it.conversationId == conversationId ||
                    (it.conversationId.isNullOrBlank() && agentId != null && it.agentId == agentId)
            }?.let { notice ->
                Box(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    ApprovalFeedback(notice)
                }
            }
            ConversationNeedDock(
                approvalRecovery = approvalRecovery,
                item = dockItem,
                layout = dockLayout,
                opened = dockOpened,
                onOpenedChange = { dockOpened = it },
                isOnline = isHostReachable,
                coordinator = inboxCoordinator,
                onItemsChanged = onInboxItemsChanged,
                onSeeInNeedsYou = { itemId -> onOpenQuestionInbox(itemId) },
                onRequestKeyboardDown = { focusManager.clearFocus() },
                onAccessRemoved = onAccessRemoved,
                // The page keeps feedback about a card that left, even if the dock shows another one.
                onCardGoneFeedback = { goneCardFeedback = it },
                answerDraft = if (dockAnswerItemId == dockItem?.id) dockAnswerDraft else "",
                onAnswerDraftChange = { text ->
                    dockAnswerItemId = dockItem?.id
                    dockAnswerDraft = text
                },
                onAnswerTypingChange = { typing -> dockAnswerTyping = typing },
            )
        }

        // 3. Docked Bottom Composer Bar
        Surface(
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (stagedAttachments.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (att in stagedAttachments) {
                            AssistChip(
                                onClick = {
                                    stagedAttachments = stagedAttachments.filterNot { it.localId == att.localId }
                                },
                                label = {
                                    Text("${att.fileName} (${byteSize(att.bytes.size.toLong())}) ×")
                                },
                            )
                        }
                    }
                }

                val activeLexicalTrigger = remember(inputDraft) {
                    ComposerLexicalTriggerParser.detect(inputDraft)
                }
                if (activeLexicalTrigger != null) {
                    ComposerAutocompleteSuggestionBar(
                        trigger = activeLexicalTrigger,
                        agents = agents,
                        skills = skills,
                        skillStatus = skillStatus,
                        onPickAgent = { pickedAgent ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val (nextText, _) = ComposerLexicalTriggerParser.applyAgentMention(
                                originalText = inputDraft,
                                trigger = activeLexicalTrigger,
                                agentNameOrId = pickedAgent.name.ifBlank { pickedAgent.id },
                            )
                            replaceDraft(nextText)
                        },
                        onPickSkill = { pickedSkill ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val (nextText, _) = ComposerLexicalTriggerParser.applySlashSkill(
                                originalText = inputDraft,
                                trigger = activeLexicalTrigger,
                                skill = pickedSkill,
                            )
                            replaceDraft(nextText)
                        },
                    )
                }

                if (isOrganisation && summary?.kind == "main") {
                    MainConversationAudienceNotice(ownBoxAgentName = ownBoxAgentName)
                }
                var toolsOpen by remember(conversationId) { mutableStateOf(false) }
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(28.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(28.dp))
                        .padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box {
                        IconButton(onClick = { toolsOpen = true }) {
                            Icon(Icons.Default.Add, stringResource(R.string.conversation_tools))
                        }
                        DropdownMenu(expanded = toolsOpen, onDismissRequest = { toolsOpen = false }) {
                            DropdownMenuItem(
                                onClick = {
                                    toolsOpen = false
                                    val prefix = if (inputDraft.isEmpty() || inputDraft.endsWith(" ")) "@" else " @"
                                    replaceDraft(inputDraft + prefix)
                                },
                                text = { Text(stringResource(R.string.conversation_mention_chip)) },
                            )
                            DropdownMenuItem(
                                onClick = {
                                    toolsOpen = false
                                    if (!inputDraft.trimStart().startsWith("/")) {
                                        replaceDraft("/$inputDraft", cursor = 1)
                                    }
                                },
                                text = { Text(stringResource(R.string.conversation_skill_chip)) },
                            )
                            DropdownMenuItem(
                                onClick = {
                                    toolsOpen = false
                                    localPickerError = null
                                    photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                text = { Text(stringResource(R.string.conversation_image_chip)) },
                            )
                            DropdownMenuItem(
                                onClick = {
                                    toolsOpen = false
                                    localPickerError = null
                                    documentPickerLauncher.launch(arrayOf("*/*"))
                                },
                                text = { Text(stringResource(R.string.conversation_file_chip)) },
                            )
                        }
                    }
                    BasicTextField(
                        value = editor,
                        onValueChange = { editor = it },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        maxLines = if (dockLayout.composerOneLine) 1 else 5,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).onFocusChanged {
                            if (it.isFocused && !listState.canScrollForward && !isSearchOpen && !browsingQuestions) {
                                followLatest = true
                            }
                        },
                        decorationBox = { field ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (inputDraft.isEmpty()) {
                                    Text(
                                        stringResource(R.string.conversation_message_hint, agentLabel),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                field()
                            }
                        },
                    )
                    IconButton(
                        onClick = {
                            localPickerError = null
                            if (isRecording) {
                                val rec = activeRecorder
                                val outFile = activeRecordingFile
                                activeRecorder = null
                                activeRecordingFile = null
                                try {
                                    rec?.stop()
                                    rec?.release()
                                    if (outFile != null && outFile.exists() && outFile.length() > 0L) {
                                        val voiceBytes = outFile.readBytes()
                                        stagedAttachments = stagedAttachments + LocalUploadAttachment(
                                            localId = "voice_${UUID.randomUUID()}",
                                            fileName = outFile.name,
                                            mimeType = "audio/mp4",
                                            kind = AttachmentMediaKind.VOICE,
                                            bytes = voiceBytes,
                                        )
                                    }
                                } catch (err: Throwable) {
                                    localPickerError = context.getString(R.string.conversation_finish_recording_failed, err.message)
                                } finally {
                                    outFile?.delete()
                                }
                            } else {
                                val hasPerm = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.RECORD_AUDIO,
                                ) == PackageManager.PERMISSION_GRANTED
                                if (!hasPerm) {
                                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                } else {
                                    startVoiceRecording(context)
                                        .onSuccess { (recorder, file) ->
                                            activeRecorder = recorder
                                            activeRecordingFile = file
                                        }
                                        .onFailure { err ->
                                            localPickerError = context.getString(R.string.conversation_start_recording_failed, err.message)
                                        }
                                }
                            }
                        },
                    ) {
                        Icon(
                            painterResource(if (isRecording) R.drawable.ic_finish_voice else R.drawable.ic_voice),
                            stringResource(if (isRecording) R.string.conversation_finish_recording else R.string.conversation_voice_chip),
                            tint = if (isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    FilledIconButton(
                        onClick = {
                            if (!hasSomethingToSend() || !wordIsFinished()) return@FilledIconButton
                            val prompt = editor.text
                            val files = stagedAttachments
                            replaceDraft("")
                            stagedAttachments = emptyList()
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            scrollAnchor = ChatScrollAnchorMachine.onUserJumpToBottom(
                                previous = scrollAnchor,
                                currentMessageCount = itemCount + 1,
                            )
                            readingQuestion = false
                            followLatest = true
                            onSendPrompt(prompt, files)
                        },
                        enabled = hasSomethingToSend() && wordFinished,
                    ) {
                        if (isHostReachable) {
                            Icon(painterResource(R.drawable.ic_chat_send), stringResource(R.string.conversation_send))
                        } else {
                            Text(stringResource(R.string.conversation_queue), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }

        // INV-2761: a task's detail and a deliverable's preview open here, inside the conversation.
        // Since INV-2762 the detail decides over the coordinators, so it needs them both; without
        // one there is nothing to read or decide with, and the pinned bar's way in stays closed.
        val openDetailWorkId = detailWorkId
        val detailConversationCoordinator = conversationCoordinator
        if (openDetailWorkId != null && detailConversationCoordinator != null) {
            WorkDetailDialog(
                workId = openDetailWorkId,
                coordinator = detailConversationCoordinator,
                inboxCoordinator = inboxCoordinator,
                isOnline = isHostReachable,
                resolveDeliverablePreview = resolveDeliverablePreview,
                // What the bar already holds of this task stands first; the read replaces it, and
                // when the read fails it is still there to be read.
                initialWork = agentWork.firstOrNull { it.id == openDetailWorkId },
                inboxItems = needItems,
                onOpenConversation = { convId ->
                    closeWorkDetail()
                    onSelectConversation(convId)
                },
                onOpenWork = { workIdToOpen -> openWorkDetail(workIdToOpen) },
                onInboxItemsChanged = onInboxItemsChanged,
                onWorkChanged = onAgentWorkChanged,
                onDismiss = { closeWorkDetail() },
            )
        }
        activePreview?.let { ticket ->
            DeliverablePreviewDialog(
                ticket = ticket,
                onRefreshTicket = {
                    ticket.sourceAttachment?.let(::openReport) ?: openDeliverablePreview(ticket.id, forceRefresh = true)
                },
                coordinator = conversationCoordinator,
                onOpenExternalUrl = { openOutsideApp(conversationCoordinator, ticket, context) { previewError = it } },
                onDismiss = ::closePreview,
                onAttachmentFailure = ::recoverAttachmentAccess,
                error = previewError,
            )
        }
    }
}

@Composable
private fun ChatSurface(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.imePadding(), content = content)
    }
}

@Composable
private fun ChatTimeSeparator(previous: String?, current: String) {
    val at = remember(current) { LocalFormats.conversationInstant(current) } ?: return
    val before = remember(previous) { LocalFormats.conversationInstant(previous) }
    if (before != null && java.time.Duration.between(before, at).toMinutes() in 0L..14L) return
    Box(Modifier.fillMaxWidth().padding(bottom = 16.dp), contentAlignment = Alignment.Center) {
        Text(
            LocalFormats.chatTime(LocalContext.current, at),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun HonestWorkingSubtitleRow(
    agentLabel: String,
    indicatorState: HonestWorkingIndicatorState,
    titleNamesAgent: Boolean,
) {
    when (indicatorState.phase) {
        HonestWorkingPhase.WORKING -> {
            val infinite = rememberInfiniteTransition(label = "working_pulse")
            val pulseAlpha by infinite.animateFloat(
                initialValue = 0.4f,
                targetValue = 1.0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 850),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "pulse_alpha",
            )
            Text(
                text = stringResource(R.string.conversation_working_status, agentLabel),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.alpha(pulseAlpha),
            )
        }

        HonestWorkingPhase.RECENTLY_COMPLETED -> {
            Text(
                text = stringResource(R.string.conversation_recently_completed, agentLabel),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.secondary,
            )
        }

        HonestWorkingPhase.OFFLINE -> Text(
            text = agentLabel,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        HonestWorkingPhase.IDLE_ONLINE -> {
            Text(
                text = if (titleNamesAgent) stringResource(R.string.conversation_online)
                    else stringResource(R.string.conversation_idle_online, agentLabel),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun BreathingStatusChip(label: String) {
    val infinite = rememberInfiniteTransition(label = "chip_pulse")
    val pulseAlpha by infinite.animateFloat(
        initialValue = 0.5f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "chip_alpha",
    )
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.alpha(pulseAlpha),
    ) {
        Text(
            text = "● $label",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/**
 * Single-line low-noise progressive-disclosure capsule (`INV-2271`):
 * Collapses `thinking` reasoning text and consecutive tool calls into a compact pill by default,
 * expanding on tap to reveal the full reasoning and tool timeline.
 */
@Composable
private fun ExpandableProcessDisclosurePillView(
    pill: ProcessDisclosurePill,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    mark: SearchMark? = null,
) {
    val collapsible = pill.canCollapse()
    val containerColor = when {
        pill.isAwaitingApproval -> MaterialTheme.colorScheme.tertiaryContainer
        pill.hasFailure -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    }
    val contentColor = when {
        pill.isAwaitingApproval -> MaterialTheme.colorScheme.onTertiaryContainer
        pill.hasFailure -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val pulseAlpha = if (pill.isLiveBreathing) {
        val infinite = rememberInfiniteTransition(label = "pill_breathing")
        val anim by infinite.animateFloat(
            initialValue = 0.55f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 800),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "pill_alpha",
        )
        anim
    } else {
        1.0f
    }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (collapsible) Modifier.clickable { onExpandedChange(!expanded) } else Modifier),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(pulseAlpha),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = pill.segments.label(),
                    style = MaterialTheme.typography.labelMedium,
                    color = contentColor,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (collapsible) {
                    Text(
                        text = stringResource(if (expanded) R.string.conversation_collapse else R.string.conversation_details),
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor,
                    )
                }
            }

            if (expanded) {
                HorizontalDivider()
                pill.thinkingText?.takeIf { it.isNotBlank() }?.let { thought ->
                    Text(thought, style = MaterialTheme.typography.bodySmall, color = contentColor)
                }
            }
            val visibleTools = if (expanded) pill.toolCalls else pill.toolCalls.filter { it.alwaysVisible() }
            if (visibleTools.isNotEmpty()) ToolProgressTimeline(entries = visibleTools, mark = mark)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommittedMessageBubble(
    bodyModifier: Modifier,
    turns: Map<String, TurnProcesses>,
    workspace: com.lumenopen.lumenbox.inbox.WorkspaceActions?,
    earlierReports: List<AttachmentSummary>,
    processChoices: HashMap<String, Boolean>,
    onProcessChange: (HashMap<String, Boolean>) -> Unit,
    item: VirtualizedChatTimelineItem.CommittedTurnItem,
    onSidechat: (() -> Unit)?,
    conversationMessages: List<CommittedMessage>,
    showAttribution: Boolean,
    searchHighlightQuery: String?,
    isFocusedSearchMatch: Boolean,
    onCopyCode: (String) -> Unit,
    cardHost: CardHost,
    onOpenDeliverableId: (String) -> Unit,
    onOpenReport: (AttachmentSummary) -> Unit,
    pendingQuestions: List<InboxDecisionItem.Question>,
    onOpenQuestionInbox: (String?) -> Unit,
    onUndeliveredAction: ((Boolean) -> Unit)?,
    onEdit: (() -> Unit)?,
    isHostReachable: Boolean,
    loadAttachmentImage: AttachmentImageLoader?,
    onAccessRemoved: (() -> Unit)?,
    onAttachmentSignIn: (() -> Unit)?,
    onAttachmentReconnect: (() -> Unit)?,
    attachmentPreviews: AttachmentPreviewCache,
    agentWork: List<WorkItemSummary> = emptyList(),
    onOpenWorkId: (String) -> Unit = {},
) {
    val message = item.message
    val isUser = (message.role as? OpenEnum.Known)?.value == MessageRole.USER
    val isAssistant = (message.role as? OpenEnum.Known)?.value == MessageRole.ASSISTANT
    val receipt = cardHost.receipts[message.id]
    val displayText = if (receipt == null) message.text else stringResource(
        R.string.card_action_summary, receipt.title, receipt.label,
    )
    val taskMentions = remember(displayText, agentWork) {
        AgentWork.mentions(displayText, agentWork).distinctBy { it.work.id }
    }
    val questionText = message.question?.takeIf { it.isNotBlank() }
    val hasPendingQuestionInConversation = questionText != null &&
        pendingQuestions.any { it.conversationId == message.conversationId }
    val questionInboxId = questionText?.let {
        ConversationQuestionInboxLinker.targetInboxId(message, conversationMessages, pendingQuestions)
    }
    val roleLabel = when (val r = message.role) {
        is OpenEnum.Known -> stringResource(messageRoleLabelRes(r.value))
        is OpenEnum.Other -> r.rawValue
    }

    val colors = MaterialTheme.colorScheme
    val mark = searchHighlightQuery?.takeIf { it.isNotBlank() }?.let {
        SearchMark(
            it,
            SpanStyle(
                background = if (isFocusedSearchMatch) colors.primary else colors.secondaryContainer,
                color = if (isFocusedSearchMatch) colors.onPrimary else colors.onSecondaryContainer,
                fontWeight = FontWeight.Bold,
            ),
        )
    }
    val bubbleContainer = when {
        isUser -> MaterialTheme.colorScheme.surfaceContainerHigh
        isAssistant -> Color.Transparent
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        Surface(
            color = bubbleContainer,
            shape = if (isUser) RoundedCornerShape(18.dp) else MaterialTheme.shapes.extraSmall,
            modifier = (if (isUser) Modifier.widthIn(max = 320.dp) else Modifier.fillMaxWidth())
                .semantics {
                    if (!showAttribution && (isUser || isAssistant)) stateDescription = roleLabel
                }
                .copyMessageOnLongPress(displayText, onSidechat),
        ) {
            Column(
                modifier = when {
                    isUser -> Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    isAssistant -> Modifier
                    else -> Modifier.padding(12.dp)
                },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showAttribution || (!isUser && !isAssistant)) {
                    Text(roleLabel, style = MaterialTheme.typography.labelLarge)
                }
                if (message.pendingSend) {
                    PendingMessageNotice(message.pendingDelivery, isHostReachable, onUndeliveredAction, onEdit)
                } else if (isUser && message.clientMessageId != null && message.sentIds.isEmpty()) {
                    Text(stringResource(R.string.conversation_message_accepted), style = MaterialTheme.typography.labelSmall)
                }

                // Single-line collapsed pill for thinking + tool runs (noise reduction)
                item.processPill?.let { pill ->
                    val turn = turns[pill.id]
                    if (turn != null && turn.pills.first().id == pill.id) {
                        val expand = turn.folded(processChoices)
                        TextButton(
                            modifier = Modifier.testTag("turn-process:${message.id}"),
                            onClick = { onProcessChange(turn.toggle(processChoices, expand)) },
                        ) {
                            Text(stringResource(
                                if (expand) R.string.conversation_expand_turn else R.string.conversation_collapse_turn,
                            ))
                        }
                        if (workspace != null && processChoices[turn.key] == true) {
                            LiveRead(message.conversationId to workspace, onAccessRemoved, {
                                workspace.forks(message.conversationId)
                            }) { list ->
                                turn.completedForks(conversationMessages, list.items).forEach { fork ->
                                    key(fork.id) {
                                        Text(fork.title, style = MaterialTheme.typography.labelLarge)
                                        LiveRead(fork.conversationId, onAccessRemoved, {
                                            workspace.runMessages(fork.conversationId)
                                        }) { page ->
                                            val report = page.items.lastOrNull {
                                                it.kind == "agent" && it.aside != true && !it.text.isNullOrBlank()
                                            }
                                            Text(report?.text ?: workspaceLabel(fork.status))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (turn?.folded(processChoices) == true) {
                        val urgent = pill.toolCalls.filter { it.alwaysVisible() }
                        if (urgent.isNotEmpty()) ToolProgressTimeline(urgent, mark)
                    } else {
                        ExpandableProcessDisclosurePillView(
                            pill = pill,
                            mark = mark,
                            expanded = turn?.expanded(pill, processChoices) ?: processChoices[pill.id] ?: pill.defaultExpanded,
                            onExpandedChange = { expanded ->
                                onProcessChange(HashMap(processChoices).apply { put(pill.id, expanded) })
                            },
                        )
                    }
                }

                if (message.text.isNotBlank()) {
                    MarkdownRichContent(
                        markdown = displayText,
                        modifier = bodyModifier,
                        attachments = if (isAssistant) message.attachments + earlierReports else emptyList(),
                        references = message.fileReferences,
                        onReport = onOpenReport,
                        mark = mark,
                        onCopyCode = onCopyCode,
                    )
                }
                if (questionText != null) {
                    if (questionText.trim() != message.text.trim()) {
                        Text(questionText, style = MaterialTheme.typography.bodyLarge)
                    }
                    if (hasPendingQuestionInConversation) {
                        OutlinedButton(onClick = { onOpenQuestionInbox(questionInboxId) }) {
                            Text(
                                if (questionInboxId != null) stringResource(R.string.conversation_answer_question)
                                else stringResource(R.string.conversation_view_questions)
                            )
                        }
                    }
                }

                if (onSidechat != null && message.sidechats.isNotEmpty()) {
                    TextButton(onClick = onSidechat) { Text(stringResource(R.string.sidechat_open)) }
                }
                val fileCards = mutableSetOf<String>()
                if (message.attachments.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (att in message.attachments) {
                            val kind = AttachmentMediaKind.infer(att.kind, att.mimeType)
                            val ratio = item.fixedAspectSkeletonRatios["att:${att.id}"]
                                ?: ConversationNoiseReducer.defaultAspectRatioForAttachment(kind)
                            val id = att.deliverableId?.takeIf { isAssistant && it.isNotBlank() }
                            val report = att.reportKey()?.takeIf { id != null || message.kind == "agent" }
                            if (kind == AttachmentMediaKind.FILE && report != null) {
                                if (fileCards.add(id ?: report)) {
                                    InlineDeliverableCard(att.id, { onOpenReport(att) }, att.name, att.sizeBytes)
                                }
                                continue
                            }
                            val deliverableId = id?.takeUnless { it in message.deliverableIds }
                            if ((isAssistant || isUser) && kind == AttachmentMediaKind.IMAGE && att.attachmentId != null) {
                                key(att.attachmentId) {
                                    AgentImageAttachment(
                                        conversationId = message.conversationId,
                                        attachment = att,
                                        aspectRatio = ratio,
                                        loadImage = loadAttachmentImage.takeIf { isHostReachable },
                                        onAccessRemoved = onAccessRemoved,
                                        onSignIn = onAttachmentSignIn,
                                        onReconnect = onAttachmentReconnect,
                                        onOpenDeliverable = onOpenDeliverableId.takeIf { deliverableId != null },
                                        cache = attachmentPreviews,
                                    )
                                }
                            } else {
                                FixedAspectAttachmentFrame(att.name, kind, att.sizeBytes, ratio)
                                if (deliverableId != null) {
                                    InlineDeliverableCard(deliverableId, title = att.name, onOpenDeliverableId = onOpenDeliverableId)
                                }
                            }
                        }
                    }
                }

                for (card in message.cards) {
                    ShowUiCardView(card = card, host = cardHost, mark = mark)
                }

                // Inline deliverable cards with fixed-height preview frame
                val remainingIds = message.deliverableIds.distinct().filterNot { it in fileCards }
                if (remainingIds.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (delivId in remainingIds) {
                            InlineDeliverableCard(
                                deliverableId = delivId,
                                onOpenDeliverableId = onOpenDeliverableId,
                            )
                        }
                    }
                }

                if (taskMentions.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (mention in taskMentions) {
                            AssistChip(
                                onClick = { onOpenWorkId(mention.work.id) },
                                label = {
                                    Text(stringResource(R.string.conversation_task_reference, mention.work.title))
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@StringRes
private fun messageRoleLabelRes(value: MessageRole): Int = when (value) {
    MessageRole.USER -> R.string.conversation_role_user
    MessageRole.ASSISTANT -> R.string.conversation_role_agent
    MessageRole.SYSTEM -> R.string.conversation_role_system
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PendingMessageNotice(
    delivery: PendingMessageDelivery?,
    isHostReachable: Boolean,
    onAction: ((Boolean) -> Unit)?,
    onEdit: (() -> Unit)?,
) {
    val failed = delivery as? PendingMessageDelivery.Failed
    val failure = failed?.problem
    val label = when (failure) {
        PendingUploadProblem.REFUSED -> R.string.conversation_message_refused
        PendingUploadProblem.SANDBOX_NOT_RUNNING -> R.string.conversation_upload_sandbox_not_running
        PendingUploadProblem.MODEL_NOT_CONFIGURED -> R.string.conversation_model_not_configured
        PendingUploadProblem.UPLOADS_REJECTED -> R.string.conversation_uploads_rejected
        PendingUploadProblem.SOURCE_MISSING -> R.string.conversation_upload_source_missing
        PendingUploadProblem.DELIVERY_UNCONFIRMED, null ->
            if (delivery == PendingMessageDelivery.Queued) R.string.conversation_message_queued
            else R.string.conversation_delivery_unconfirmed
    }
    Column {
        Text(
            stringResource(label),
            color = if (failure != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        failed?.reason?.takeIf { it.isNotBlank() }?.let { Text(it) }
        if (delivery != null && onAction != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onEdit != null && failure != null && failure != PendingUploadProblem.SOURCE_MISSING) {
                    TextButton(onClick = onEdit) { Text(stringResource(R.string.conversation_edit_refused)) }
                }
                if (isHostReachable && failure?.canRetry == true) {
                    TextButton(onClick = { onAction(true) }) { Text(stringResource(R.string.organisation_discovery_retry)) }
                }
                TextButton(onClick = { onAction(false) }) { Text(stringResource(R.string.conversation_remove_from_queue)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UndeliveredActions(
    canRetry: Boolean,
    onAction: (Boolean) -> Unit,
) {
    Column {
        Text(stringResource(R.string.conversation_not_delivered), color = MaterialTheme.colorScheme.error)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = canRetry, onClick = { onAction(true) }) { Text(stringResource(R.string.organisation_discovery_retry)) }
            TextButton(onClick = { onAction(false) }) { Text(stringResource(R.string.conversation_delete)) }
        }
    }
}

@Composable
private fun FixedAspectAttachmentFrame(
    name: String,
    kind: AttachmentMediaKind,
    sizeBytes: Long?,
    aspectRatio: Float,
) {
    val sizeSuffix = sizeBytes?.let { " · ${byteSize(it)}" }.orEmpty()
    if (kind == AttachmentMediaKind.IMAGE) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 180.dp)
                .aspectRatio(aspectRatio, matchHeightConstraintsFirst = false),
        ) {
            Box(
                modifier = Modifier.padding(12.dp),
                contentAlignment = Alignment.BottomStart,
            ) {
                Text(
                    text = stringResource(R.string.conversation_image_attachment, name, sizeSuffix),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    } else {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = stringResource(
                    if (kind == AttachmentMediaKind.VOICE) R.string.conversation_voice_attachment
                    else R.string.conversation_file_attachment,
                    name,
                    sizeSuffix,
                ),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
internal fun InlineDeliverableCard(
    deliverableId: String,
    onOpenDeliverableId: (String) -> Unit,
    title: String? = null,
    sizeBytes: Long? = null,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenDeliverableId(deliverableId) },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.conversation_deliverable_card_title) +
                        sizeBytes?.let { " · ${byteSize(it)}" }.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    title ?: deliverableId,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            OutlinedButton(onClick = { onOpenDeliverableId(deliverableId) }) {
                Text(stringResource(R.string.conversation_deliverable_card_preview))
            }
        }
    }
}

@Composable
private fun LiveTurnStreamingBubble(
    bodyModifier: Modifier,
    item: VirtualizedChatTimelineItem.LiveStreamingTurnItem,
    onCopyCode: (String) -> Unit,
    cardHost: CardHost,
) {
    val draft = item.draft
    Card(
        colors = CardDefaults.cardColors(
            containerColor = Color.Transparent,
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().copyMessageOnLongPress(draft.responseText),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.conversation_role_agent), style = MaterialTheme.typography.labelLarge)
                if (item.showBreathingIndicator) {
                    BreathingStatusChip(label = stringResource(R.string.conversation_generating_chip))
                } else {
                    Text(
                        if (draft.isRunning) stringResource(R.string.conversation_disconnected_waiting)
                        else stringResource(R.string.conversation_stopped),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (draft.responseText.isNotBlank()) {
                MarkdownRichContent(
                    markdown = draft.responseText,
                    stream = if (draft.isRunning) remember(draft.turnId) { StreamingMarkdown() } else null,
                    modifier = if (draft.isRunning) bodyModifier.then(streamingHeightFloor(draft.turnId, draft.responseText)) else bodyModifier,
                    onCopyCode = onCopyCode,
                )
            }

            item.processPill?.let { pill ->
                var expanded by rememberSaveable(pill.id) { mutableStateOf(pill.defaultExpanded) }
                ExpandableProcessDisclosurePillView(pill, expanded, { expanded = it })
            }

            for (card in draft.cards) {
                ShowUiCardView(card = card, host = cardHost)
            }
        }
    }
}

@Composable
private fun ToolProgressTimeline(entries: List<ToolTimelineEntry>, mark: SearchMark?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (tool in entries) {
            val statusBadge = when (val st = tool.status) {
                is OpenEnum.Known -> stringResource(toolRunStatusBadgeRes(st.value))
                is OpenEnum.Other -> st.rawValue
            }
            val summarySuffix = tool.summary?.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
            Text(
                text = mark.plainText("[$statusBadge] ${tool.name}$summarySuffix"),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@StringRes
private fun toolRunStatusBadgeRes(value: ToolRunStatus): Int = when (value) {
    ToolRunStatus.RUNNING -> R.string.conversation_tool_running
    ToolRunStatus.COMPLETED -> R.string.conversation_tool_completed
    ToolRunStatus.FAILED -> R.string.conversation_tool_failed
    ToolRunStatus.AWAITING_APPROVAL -> R.string.conversation_tool_awaiting_approval
}

@Composable
internal fun MarkdownRichContent(
    markdown: String,
    modifier: Modifier = Modifier,
    stream: StreamingMarkdown? = null,
    attachments: List<AttachmentSummary> = emptyList(),
    references: List<MessageFileReference> = emptyList(),
    onReport: (AttachmentSummary) -> Unit = {},
    mark: SearchMark? = null,
    onCopyCode: ((String) -> Unit)? = null,
) {
    val blocks = remember(stream, markdown) { stream?.parse(markdown) ?: MarkdownBlockParser.parse(markdown) }
    Column(modifier) {
        for ((index, block) in blocks.withIndex()) {
            if (index > 0) {
                val gap = when {
                    block is MarkdownBlock.Heading -> 20.dp
                    blocks[index - 1] is MarkdownBlock.Heading -> 6.dp
                    else -> 12.dp
                }
                Spacer(Modifier.height(gap))
            }
            MarkdownBlockView(block, attachments, references, onReport, mark, onCopyCode)
        }
    }
}

@Composable
private fun MarkdownBlockView(
    block: MarkdownBlock,
    attachments: List<AttachmentSummary>,
    references: List<MessageFileReference>,
    onReport: (AttachmentSummary) -> Unit,
    mark: SearchMark?,
    onCopyCode: ((String) -> Unit)?,
) {
    val context = LocalContext.current
    val inline: @Composable (String) -> AnnotatedString = { source ->
        markdownInline(source, mark, attachments, onReport, references)
    }
    val body = MaterialTheme.typography.bodyLarge.copy(
        letterSpacing = 0.sp,
        lineHeight = 1.625.em,
        lineBreak = LineBreak.Paragraph,
    )
    val measure = Modifier.widthIn(max = 640.dp)
    when (block) {
        MarkdownBlock.Divider -> HorizontalDivider()
        is MarkdownBlock.Heading -> {
            val size = when (block.level) {
                1 -> 22.sp
                2 -> 19.sp
                else -> 16.sp
            }
            MathText(
                text = inline(block.text),
                modifier = measure,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = size,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 1.35.em,
                    lineBreak = LineBreak.Heading,
                ),
            )
        }

        is MarkdownBlock.Paragraph -> {
            MathText(
                text = inline(block.text),
                modifier = measure,
                style = body,
            )
        }

        is MarkdownBlock.BulletList -> {
            Column(modifier = measure, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (bulletItem in block.items) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("•", style = body, modifier = Modifier.alignByBaseline())
                        MathText(
                            text = inline(bulletItem),
                            style = body.copy(lineBreak = LineBreak.Heading),
                            modifier = Modifier.alignByBaseline(),
                        )
                    }
                }
            }
        }

        is MarkdownBlock.Table -> {
            InlineMarkdownTableView(block, inline)
        }

        is MarkdownBlock.CodeFence -> {
            SyntaxHighlightedCodeBlockView(
                language = block.language,
                code = block.code,
                mark = mark,
                onCopy = {
                    if (onCopyCode != null) {
                        onCopyCode(block.code)
                    } else {
                        copyTextToClipboard(context, block.code)
                    }
                },
            )
        }
    }
}

@Composable
private fun SyntaxHighlightedCodeBlockView(
    language: String?,
    code: String,
    mark: SearchMark?,
    onCopy: () -> Unit,
) {
    var copiedRecently by remember { mutableStateOf(false) }
    val spans = remember(code, language) { MarkdownBlockParser.tokenizeCode(code, language) }

    LaunchedEffect(copiedRecently) {
        if (copiedRecently) {
            delay(1_800L)
            copiedRecently = false
        }
    }

    val keywordColor = MaterialTheme.colorScheme.primary
    val stringColor = MaterialTheme.colorScheme.tertiary
    val commentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
    val numberColor = MaterialTheme.colorScheme.secondary
    val plainColor = MaterialTheme.colorScheme.onSurface

    val highlightedCode = remember(spans, keywordColor, stringColor, commentColor, numberColor, plainColor) {
        buildAnnotatedString {
            for (span in spans) {
                val style = when (span.kind) {
                    CodeTokenKind.KEYWORD -> SpanStyle(color = keywordColor, fontWeight = FontWeight.SemiBold)
                    CodeTokenKind.STRING -> SpanStyle(color = stringColor)
                    CodeTokenKind.COMMENT -> SpanStyle(color = commentColor)
                    CodeTokenKind.NUMBER -> SpanStyle(color = numberColor)
                    CodeTokenKind.PLAIN -> SpanStyle(color = plainColor)
                }
                withStyle(style) {
                    append(span.text)
                }
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        val plain = language.isNullOrBlank() || language.lowercase() in setOf("text", "txt", "plaintext", "plain")
        val copyButton = @Composable {
            TextButton(
                onClick = {
                    copiedRecently = true
                    onCopy()
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(
                    stringResource(when {
                        copiedRecently -> R.string.conversation_code_copied
                        plain -> R.string.conversation_copy_plain
                        else -> R.string.conversation_copy_code
                    }),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        val body = @Composable { modifier: Modifier ->
            Text(
                text = remember(highlightedCode, mark) { mark?.applyTo(highlightedCode) ?: highlightedCode },
                modifier = modifier.horizontalScroll(rememberScrollState()).padding(10.dp),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                softWrap = false,
            )
        }
        if (plain) {
            Row(Modifier.fillMaxWidth()) {
                body(Modifier.weight(1f))
                copyButton()
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = language.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    copyButton()
                }
                body(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun InlineMarkdownTableView(
    table: MarkdownBlock.Table,
    inline: @Composable (String) -> AnnotatedString,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints {
            val columns = table.headers.size
            val tableWidth = maxOf(maxWidth, 96.dp * columns)
            Column(Modifier.horizontalScroll(rememberScrollState()).width(tableWidth)) {
                for (rowIndex in -1 until table.rows.size) {
                    val header = rowIndex == -1
                    val row = if (header) table.headers else table.rows[rowIndex]
                    if (!header) HorizontalDivider()
                    Row(Modifier.fillMaxWidth()) {
                        table.headers.indices.forEach { index ->
                            MathText(
                                text = inline(row.getOrNull(index).orEmpty()),
                                style = if (header) MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                                    else MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f).padding(8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Modifier.copyMessageOnLongPress(text: String, onSidechat: (() -> Unit)? = null): Modifier {
    if (text.isBlank() && onSidechat == null) return this
    val sideLabel = stringResource(R.string.sidechat_title)
    val currentSidechat by androidx.compose.runtime.rememberUpdatedState(onSidechat)
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val label = stringResource(R.string.conversation_copy_message)
    val feedback = stringResource(R.string.conversation_message_copied)
    val copy = {
        copyTextToClipboard(context, text)
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        Toast.makeText(context, feedback, Toast.LENGTH_SHORT).show()
    }
    return semantics(mergeDescendants = true) {
        customActions = buildList {
            if (text.isNotBlank()) add(CustomAccessibilityAction(label) { copy(); true })
            if (onSidechat != null) add(CustomAccessibilityAction(sideLabel) { onSidechat(); true })
        }
    }.pointerInput(text, context, haptic, feedback) {
        detectTapGestures(onLongPress = {
            currentSidechat?.let {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                it()
            } ?: copy()
        })
    }
}

internal fun copyTextToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("code", text))
}

/**
 * Work board (`GET /api/v1/board` & `GET /api/v1/work`) and short-lived expiring link deliverable
 * preview (`GET /api/v1/deliverables/{id}`, `docs/106 §4.2`, INV-2257).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkBoardAndDeliverablesSection(
    connectionId: String,
    isOnline: Boolean,
    coordinator: ConversationAndBoardCoordinator,
    requestedDeliverableId: String?,
    onConsumeRequestedDeliverableId: () -> Unit,
    onJumpToConversation: (String) -> Unit,
    onAccessRemoved: (() -> Unit)? = null,
    // INV-2762: the task list above the board, its filters, and the detail a row or a board card
    // opens (hosted by the pane, which decides over the inbox coordinator).
    taskListRevision: Int = 0,
    onOpenTaskDetail: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var board by remember(connectionId) { mutableStateOf(coordinator.readCachedBoard()) }
    var workItems by remember(connectionId) { mutableStateOf(coordinator.readCachedWorkItems()) }
    var deliverables by remember(connectionId) { mutableStateOf(coordinator.readCachedDeliverables()) }
    var waitsOnMeOnly by remember(connectionId) { mutableStateOf(false) }
    // The task list's filters (INV-2762): what the person owes on first, one agent's, or everything.
    var taskFilter by rememberSaveable(connectionId) { mutableStateOf(WorkFilter.OWES_ME) }
    var taskAgentFilter by rememberSaveable(connectionId) { mutableStateOf<String?>(null) }
    var activePreview by remember { mutableStateOf<DeliverablePreviewTicket?>(null) }
    var busyDeliverableId by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember(connectionId) { mutableStateOf<String?>(null) }
    // What went wrong with the preview open now (INV-2762): said in the preview, not behind it.
    var previewErrorOfBoard by remember { mutableStateOf<String?>(null) }
    var failedDeliverableId by remember(connectionId) { mutableStateOf<String?>(null) }
    // Whether the task list was read whole (`INV-2762`): a read that failed, or stopped short,
    // leaves what was kept before it on screen and says so above it.
    var taskListNotWhole by remember(connectionId) { mutableStateOf(false) }

    fun openDeliverablePreview(deliverableId: String) {
        busyDeliverableId = deliverableId
        failedDeliverableId = null
        previewErrorOfBoard = null
        scope.launch {
            try {
                activePreview = coordinator.resolveDeliverablePreview(deliverableId, forceRefresh = true)
            } catch (err: CancellationException) {
                throw err
            } catch (err: ApiEnvelopeException) {
                if (err.envelope.isAccessRemoved) {
                    onAccessRemoved?.invoke()
                } else {
                    previewErrorOfBoard = context.getString(R.string.board_open_deliverable_failed, err.envelope.code, err.envelope.error)
                    failedDeliverableId = deliverableId
                }
            } catch (err: Throwable) {
                previewErrorOfBoard = when (err) {
                    is ConversationBoardException -> err.reason.text(context)
                    is OrganisationAuthException -> err.failureText(context)
                    else -> context.getString(R.string.board_signed_link_unavailable)
                }
                failedDeliverableId = deliverableId
            } finally {
                busyDeliverableId = null
            }
        }
    }

    // The board and the task list are read each on its own (`INV-2762`): an installation may
    // answer the work list and not the board, and the tasks are not the board's to hold back.
    // A task read that fails, or stops short, leaves what was kept before it, and says so.
    suspend fun refreshBoardAndTasks(onBoardFailed: ((Throwable) -> Unit)? = null) {
        runCatching { board = coordinator.refreshBoard() }.onFailure { err ->
            if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                onAccessRemoved?.invoke()
            } else {
                onBoardFailed?.invoke(err)
            }
        }
        runCatching {
            // Every page, always: the board's filter is applied where the board is drawn, and the
            // task list above it reads this same list under a filter of its own.
            val read = coordinator.readAllWorkItems()
            if (read.items.isNotEmpty() || read.complete) workItems = read.items
            taskListNotWhole = !read.complete
            deliverables = coordinator.readCachedDeliverables()
        }.onFailure { err ->
            if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                onAccessRemoved?.invoke()
            } else {
                taskListNotWhole = true
            }
        }
    }

    LaunchedEffect(connectionId, isOnline, taskListRevision) {
        if (isOnline) {
            refreshBoardAndTasks()
        }
    }

    LaunchedEffect(requestedDeliverableId) {
        val targetId = requestedDeliverableId
        if (!targetId.isNullOrBlank()) {
            onConsumeRequestedDeliverableId()
            openDeliverablePreview(targetId)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // The task list (INV-2762): what the person owes on first, by agent or over all of them;
        // a row and a board card open the task's detail, the board stays by column as it is.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val taskRows = WorkList.rows(workItems, taskFilter, taskAgentFilter)
                Text(stringResource(R.string.task_list_title, taskRows.size), style = MaterialTheme.typography.titleMedium)
                if (taskListNotWhole) {
                    Text(
                        stringResource(R.string.task_list_not_whole),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("task-list-not-whole"),
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (filter in WorkFilter.entries) {
                        FilterChip(
                            selected = taskFilter == filter,
                            onClick = { taskFilter = filter },
                            label = { Text(filter.text()) },
                            modifier = Modifier.testTag("task-filter-${filter.name.lowercase().replace('_', '-')}"),
                        )
                    }
                    FilterChip(
                        selected = taskAgentFilter == null,
                        onClick = { taskAgentFilter = null },
                        label = { Text(stringResource(R.string.task_filter_all_agents)) },
                        modifier = Modifier.testTag("task-filter-all-agents"),
                    )
                    for (agent in WorkList.agents(workItems)) {
                        FilterChip(
                            selected = taskAgentFilter == agent.id,
                            onClick = { taskAgentFilter = agent.id },
                            label = { Text(agent.name, maxLines = 1) },
                            modifier = Modifier.testTag("task-agent-${agent.id}"),
                        )
                    }
                }
                if (taskRows.isEmpty()) {
                    Text(stringResource(R.string.task_list_empty), style = MaterialTheme.typography.bodyMedium)
                } else {
                    for (item in taskRows) {
                        HorizontalDivider()
                        TaskListRow(item = item, onOpenTaskDetail = onOpenTaskDetail)
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.board_title), style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = waitsOnMeOnly,
                            onClick = { waitsOnMeOnly = !waitsOnMeOnly },
                            label = { Text(stringResource(R.string.board_waits_on_me_filter)) },
                        )
                        if (isOnline) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        errorMessage = null
                                        runCatching { coordinator.syncDurableChanges() }
                                        refreshBoardAndTasks { err -> errorMessage = err.failureText(context) }
                                    }
                                },
                            ) {
                                Text(stringResource(R.string.board_refresh))
                            }
                        }
                    }
                }

                errorMessage?.let { msg ->
                    Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                if (board.columns.isNotEmpty()) {
                    for (col in board.columns) {
                        val visibleCards = if (waitsOnMeOnly) col.cards.filter { it.waitsOnMe } else col.cards
                        HorizontalDivider()
                        Text(
                            if (waitsOnMeOnly) col.title else "${col.title} (${col.total})",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        for (card in visibleCards) {
                            WorkCardRow(
                                item = card,
                                busyDeliverableId = busyDeliverableId,
                                onJumpToConversation = onJumpToConversation,
                                onPreviewDeliverable = { openDeliverablePreview(it) },
                                onOpenTaskDetail = onOpenTaskDetail,
                            )
                        }
                    }
                } else {
                    val visibleWork = if (waitsOnMeOnly) workItems.filter { it.waitsOnMe } else workItems
                    if (visibleWork.isEmpty()) {
                        Text(stringResource(R.string.board_no_cards), style = MaterialTheme.typography.bodyMedium)
                    } else {
                        for (item in visibleWork) {
                            HorizontalDivider()
                            WorkCardRow(
                                item = item,
                                busyDeliverableId = busyDeliverableId,
                                onJumpToConversation = onJumpToConversation,
                                onPreviewDeliverable = { openDeliverablePreview(it) },
                                onOpenTaskDetail = onOpenTaskDetail,
                            )
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.board_deliverable_list_title, deliverables.size), style = MaterialTheme.typography.titleMedium)
                if (deliverables.isEmpty()) {
                    Text(stringResource(R.string.board_deliverable_list_empty), style = MaterialTheme.typography.bodySmall)
                } else {
                    for (deliv in deliverables) {
                        HorizontalDivider()
                        DeliverableMetadataRow(
                            item = deliv,
                            busy = busyDeliverableId == deliv.id,
                            isOnline = isOnline,
                            onPreview = { openDeliverablePreview(deliv.id) },
                        )
                    }
                }
            }
        }
    }

    if (activePreview == null) failedDeliverableId?.let { id ->
        AlertDialog(
            onDismissRequest = { failedDeliverableId = null },
            text = { Text(previewErrorOfBoard.orEmpty()) },
            confirmButton = {
                TextButton(onClick = { openDeliverablePreview(id) }) {
                    Text(stringResource(R.string.organisation_discovery_retry))
                }
            },
            dismissButton = {
                TextButton(onClick = { failedDeliverableId = null }) {
                    Text(stringResource(R.string.board_close))
                }
            },
        )
    }
    activePreview?.let { ticket ->
        DeliverablePreviewDialog(
            ticket = ticket,
            onRefreshTicket = { openDeliverablePreview(ticket.id) },
            coordinator = coordinator,
            onOpenExternalUrl = { openOutsideApp(coordinator, ticket, context) { previewErrorOfBoard = it } },
            onDismiss = {
                activePreview = null
                failedDeliverableId = null
                previewErrorOfBoard = null
            },
            error = previewErrorOfBoard,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkCardRow(
    item: WorkItemSummary,
    busyDeliverableId: String?,
    onJumpToConversation: (String) -> Unit,
    onPreviewDeliverable: (String) -> Unit,
    onOpenTaskDetail: (String) -> Unit = {},
) {
    val stateLabel = workStateLabel(item)
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small,
        // A board card opens the task's detail, as a row of the list does (INV-2762).
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenTaskDetail(item.id) },
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("${item.title} · $stateLabel", style = MaterialTheme.typography.bodyMedium)
            item.summary?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item.conversationId?.takeIf { it.isNotBlank() }?.let { convId ->
                    OutlinedButton(onClick = { onJumpToConversation(convId) }) {
                        Text(stringResource(R.string.board_open_conversation))
                    }
                }
                for (deliverable in item.deliverables) {
                    Button(
                        onClick = { onPreviewDeliverable(deliverable.id) },
                        enabled = busyDeliverableId != deliverable.id,
                    ) {
                        Text(stringResource(R.string.board_view_deliverable))
                    }
                }
            }
        }
    }
}

/**
 * One row of the task list (INV-2762): its title and state — a visible mark when it waits on the
 * person —, the agent it is with, when it is due, and what is owed on it. Tapping opens the
 * task's detail.
 */
@Composable
private fun TaskListRow(item: WorkItemSummary, onOpenTaskDetail: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenTaskDetail(item.id) }
            .padding(vertical = 6.dp)
            .testTag("task-row-${item.id}"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                item.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                modifier = Modifier.weight(1f, fill = false),
            )
            StatePill(
                text = workStateLabel(item),
                emphasized = item.waitsOnMe,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val agent = item.agentName ?: item.agentId
            if (!agent.isNullOrBlank()) {
                Text(agent, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            formatMomentOrRaw(item.due)?.let { due ->
                Text(
                    stringResource(R.string.task_row_due, due),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            when (val owed = WaitKind.of(item.waitKind)) {
                is OpenEnum.Known -> Text(
                    owed.value.text(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                // A kind this client was not built with is shown as the server sent it.
                is OpenEnum.Other -> Text(
                    owed.rawValue,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                null -> Unit
            }
        }
    }
}

@Composable
internal fun DeliverableMetadataRow(
    item: DeliverableMetadata,
    busy: Boolean,
    isOnline: Boolean,
    onPreview: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.bodyMedium)
            val sizeText = item.sizeBytes?.let { byteSize(it) }
            Text(
                listOfNotNull(item.mimeType, sizeText, item.createdAt).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Button(onClick = onPreview, enabled = !busy && isOnline) {
            Text(stringResource(R.string.board_preview_link))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeliverablePreviewDialog(
    coordinator: ConversationAndBoardCoordinator?,
    ticket: DeliverablePreviewTicket,
    onRefreshTicket: () -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onDismiss: () -> Unit,
    // What went wrong with this preview — a link that could not be renewed, a file that could not be
    // opened — said here, where the person is looking (`INV-2762`).
    error: String? = null,
    onAttachmentFailure: (Throwable) -> Unit = {},
) {
    val context = LocalContext.current
    var preview by remember(ticket) { mutableStateOf(ticket.inlinePreviewText) }
    var loading by remember(ticket) { mutableStateOf(ticket.isMarkdown() && preview == null) }
    var failure by remember(ticket) { mutableStateOf<String?>(null) }
    LaunchedEffect(ticket, coordinator) {
        if (!loading) return@LaunchedEffect
        try {
            preview = withContext(Dispatchers.IO) { coordinator?.readMarkdownPreview(ticket) }
            if (preview.isNullOrBlank()) failure = context.getString(R.string.work_detail_preview_unavailable)
        } catch (err: CancellationException) {
            throw err
        } catch (err: Exception) {
            failure = context.getString(R.string.work_detail_preview_unavailable)
            if (ticket.sourceAttachment != null) onAttachmentFailure(err)
        } finally {
            loading = false
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        ticket.title,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.board_close)) }
                }
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val expiry = LocalFormats.conversationMoment(context, ticket.expiresAt)
                    Text(
                        if (expiry != null) stringResource(R.string.board_preview_expiry, expiry)
                        else stringResource(R.string.board_preview_expiry_unknown),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    (error ?: failure)?.takeIf { it.isNotBlank() }?.let { said ->
                        Text(
                            said,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("preview-error"),
                        )
                    }
                    if (loading) CircularProgressIndicator()
                    preview?.takeIf { it.isNotBlank() }?.let {
                        HorizontalDivider()
                        MarkdownRichContent(markdown = it)
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                ) {
                    // Only a successfully decoded, complete UTF-8 download is a saveable original.
                    if (ticket.isMarkdown() && ticket.inlinePreviewText == null) {
                        preview?.let { SaveMarkdownButton(ticket, it) }
                    }
                    OutlinedButton(onClick = onRefreshTicket) { Text(stringResource(R.string.board_renew_link)) }
                    Button(onClick = { onOpenExternalUrl(ticket.url) }) {
                        Text(stringResource(R.string.board_open_securely))
                    }
                }
            }
        }
    }
}

@Composable
private fun SaveMarkdownButton(ticket: DeliverablePreviewTicket, source: String) {
    val activity = LocalActivity.current as? MainActivity ?: return
    OutlinedButton(
        enabled = !activity.markdownSave.busy,
        onClick = { activity.saveMarkdown(deliverableDisplayName(ticket), source) },
    ) { Text(stringResource(R.string.board_save_file)) }
}

private suspend fun readUriIntoAttachment(
    context: Context,
    uri: Uri,
    explicitKind: AttachmentMediaKind?,
): Result<LocalUploadAttachment> = withContext(Dispatchers.IO) {
    runCatching {
        val resolver = context.contentResolver
        val mimeType = resolver.getType(uri) ?: when (explicitKind) {
            AttachmentMediaKind.IMAGE -> "image/jpeg"
            AttachmentMediaKind.VOICE -> "audio/mp4"
            else -> "application/octet-stream"
        }
        var displayName = "attachment_${System.currentTimeMillis()}"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                cursor.getString(idx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
            }
        }
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error(context.getString(R.string.conversation_open_selected_failed))
        LocalUploadAttachment(
            localId = "att_${UUID.randomUUID()}",
            fileName = displayName,
            mimeType = mimeType,
            kind = explicitKind ?: AttachmentMediaKind.infer(null, mimeType),
            bytes = bytes,
        )
    }
}

private fun startVoiceRecording(context: Context): Result<Pair<MediaRecorder, File>> = runCatching {
    val outFile = File(context.cacheDir, "voice_${System.currentTimeMillis()}.m4a")
    val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        MediaRecorder(context)
    } else {
        @Suppress("DEPRECATION")
        MediaRecorder()
    }
    try {
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        recorder.setAudioEncodingBitRate(64_000)
        recorder.setAudioSamplingRate(16_000)
        recorder.setOutputFile(outFile.absolutePath)
        recorder.prepare()
        recorder.start()
        recorder to outFile
    } catch (err: Throwable) {
        runCatching { recorder.release() }
        outFile.delete()
        throw err
    }
}

/** A size the way this phone writes it (`INV-2764`). */
@Composable
private fun byteSize(bytes: Long): String = LocalFormats.byteSize(LocalContext.current, bytes)
