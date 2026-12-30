package com.lumenopen.lumenbox.app.ui

import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.annotation.StringRes
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import android.net.Uri
import android.util.Log
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.words.decideText
import com.lumenopen.lumenbox.app.words.failureText
import com.lumenopen.lumenbox.app.words.text
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.ConversationBoardException
import com.lumenopen.lumenbox.conversation.DeliverablePreviewTicket
import com.lumenopen.lumenbox.conversation.WorkItemSummary
import com.lumenopen.lumenbox.conversation.WorkNode
import com.lumenopen.lumenbox.conversation.WorkStateKind
import com.lumenopen.lumenbox.conversation.WorkTree
import com.lumenopen.lumenbox.generated.models.WorkChange
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.WorkResolutionKind
import com.lumenopen.lumenbox.roster.OthersInboxRead
import kotlinx.coroutines.launch

/**
 * A task's detail (INV-2761, full since INV-2762): what the conversation's pin bar, a task named
 * in the words, a deliverable's card, a row of 「事 › 任务」 and a row of 「需要你」 open. It shows
 * what the contract's `Work` carries — title, state, agent, what it waits on the person for, the
 * request and the latest progress — and, since INV-2762, the breakdown into its sub-tasks, its
 * history read from the top down, and the four decisions made here rather than by jumping back to
 * the conversation.
 *
 * The decisions go through [NeedsYouInboxCoordinator.decideWork]; a server refusal
 * (`decision-refused`, HTTP 409) is shown exactly as the server worded it, next to the buttons,
 * and nothing else changes. After a decision the work, its history, the inbox and the list are
 * read again.
 */
@Composable
internal fun WorkDetailDialog(
    workId: String,
    coordinator: ConversationAndBoardCoordinator,
    inboxCoordinator: NeedsYouInboxCoordinator?,
    isOnline: Boolean,
    resolveDeliverablePreview: suspend (String, Boolean) -> DeliverablePreviewTicket?,
    // What the caller already holds of this task (INV-2762): shown at once, in place of the wait,
    // and replaced by what is read. When the read fails, what was held stays readable.
    initialWork: WorkItemSummary? = null,
    inboxItems: List<InboxDecisionItem>,
    onOpenConversation: (String) -> Unit,
    onOpenWork: (String) -> Unit,
    onInboxItemsChanged: (List<InboxDecisionItem>) -> Unit,
    onWorkChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val decisionFailedFeedback = stringResource(R.string.inbox_action_failed)

    var work by remember(workId) { mutableStateOf(initialWork) }
    var loading by remember(workId) { mutableStateOf(initialWork == null) }
    var errorMessage by remember(workId) { mutableStateOf<String?>(null) }
    var children by remember(workId) { mutableStateOf<List<WorkNode>>(emptyList()) }
    var history by remember(workId) { mutableStateOf<List<WorkChange>>(emptyList()) }
    // Which opening of a task's detail is the current one: an answer to an opening that was
    // replaced while a read was still on its way is not this dialog's to show.
    var request by remember(workId) { mutableIntStateOf(0) }

    var busyDecision by remember(workId) { mutableStateOf(false) }
    var refusedReason by remember(workId) { mutableStateOf<String?>(null) }
    var queuedOffline by remember(workId) { mutableStateOf(false) }
    var decisionError by remember(workId) { mutableStateOf<String?>(null) }
    var putOffOpen by remember(workId) { mutableStateOf(false) }
    var stopOpen by remember(workId) { mutableStateOf(false) }
    // A part that could not be read says so where it stands, instead of standing there empty.
    var historyUnavailable by remember(workId) { mutableStateOf(false) }
    var breakdownUnavailable by remember(workId) { mutableStateOf(false) }

    var activePreview by remember { mutableStateOf<DeliverablePreviewTicket?>(null) }
    var busyDeliverableId by remember { mutableStateOf<String?>(null) }
    var previewError by remember { mutableStateOf<String?>(null) }
    // The task the dialog is on now, read when an answer comes rather than when it was asked
    // (`INV-2762`): the dialog stays alive when it moves on to a sub-task.
    val currentWorkId by rememberUpdatedState(workId)
    // A preview belongs to the task it was asked for. The dialog stays alive when it moves on to
    // another task (a sub-task tapped in the breakdown), so what was asked for the one before is
    // put away, and an answer that comes late is not this task's to show.
    LaunchedEffect(workId) {
        activePreview = null
        previewError = null
        busyDeliverableId = null
    }

    /**
     * One read of everything the dialog shows: the work, what was made for it, and its history.
     * The two parts under the work are each read on their own ([readPart]): one that cannot be
     * read says so where it stands, and neither keeps the other from being read — nor the inbox
     * from being read again after a decision. `topLevelId` is the work's own top; the tree of that
     * read, cut at the root, is the breakdown.
     */
    suspend fun readAll(currentRequest: Int, refreshed: WorkItemSummary? = null) {
        // Offline, the task as the caller knows it stands in for the read the installation cannot
        // give; asked and answered "not found" is another matter — then there is nothing to show.
        val read = refreshed ?: coordinator.getWork(workId) ?: initialWork?.takeIf { !isOnline }
        if (request != currentRequest) return
        work = read
        if (read == null) return
        val topLevelId = read.topLevelId?.takeIf { it.isNotBlank() } ?: workId
        val underTop = readPart { coordinator.readWorkUnder(topLevelId) }
        val changes = readPart { coordinator.readAllWorkHistory(workId) }
        // Both reads are in before anything of them is shown: a read that a later one superseded
        // sets no flag here, and so cannot hide what the later one showed.
        if (request != currentRequest) return
        val under = underTop.getOrNull()
        val story = changes.getOrNull()
        // A part that did not come back, or came back only in part, is said to be that — not a
        // task without sub-tasks or without a history; what was read before it stays on screen.
        breakdownUnavailable = under == null || !under.complete
        historyUnavailable = story == null || !story.complete
        if (under != null && (under.complete || under.items.isNotEmpty())) {
            children = WorkTree.of(read, under.items).children
        }
        if (story != null && (story.complete || story.changes.isNotEmpty())) {
            history = story.changes
        }
    }

    var refreshPending by remember(workId) { mutableStateOf(false) }
    val remoteRevision by coordinator.remoteWorkRevision.collectAsState()
    val waitingItems = inboxItems.filter { it.workId == workId }.map { it.id }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(workId, coordinator, isOnline, remoteRevision, waitingItems, lifecycle) {
        request += 1
        val currentRequest = request
        loading = true
        errorMessage = null
        try {
            readAll(currentRequest)
        } catch (err: CancellationException) {
            throw err
        } catch (err: ConversationBoardException) {
            errorMessage = err.reason.text(context)
        } catch (err: Throwable) {
            // A sign-in that ran out says so in words, not as `auth: …` (INV-2764); the rest as before.
            errorMessage = err.failureText(context)
        } finally {
            if (request == currentRequest) loading = false
        }
        if (!isOnline) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (work?.waitsOnMe == true || refreshPending) {
                delay(8_000)
                if (busyDecision) continue
                if (work?.waitsOnMe == true) {
                    val pollRequest = request
                    val latest = readPart { coordinator.getWork(workId) }
                    if (request != pollRequest || busyDecision) continue
                    if (latest.isSuccess && latest.getOrNull() != work) {
                        work = latest.getOrNull()
                        refreshPending = inboxCoordinator != null
                        onWorkChanged()
                        latest.getOrNull()?.let { readAll(pollRequest, it) }
                    }
                }
                if (refreshPending && inboxCoordinator != null) {
                    OthersInboxRead.read { inboxCoordinator.refreshInbox() }.onSuccess {
                        refreshPending = false
                        onInboxItemsChanged(it)
                    }
                }
            }
        }
    }

    // The four decisions (INV-2762), made here: sent, then everything the dialog shows is read
    // again, the inbox with it. A refusal is the server's own sentence, shown as it stands.
    val offered = if (work?.waitsOnMe == true && inboxCoordinator != null) {
        WorkResolutionKind.entries.filter { resolution ->
            inboxItems.any { it.workId == workId && it.isDecision && it.may(resolution.wireName) }
        }
    } else {
        emptyList()
    }

    fun decide(kind: WorkResolutionKind, until: String? = null) {
        if (kind !in offered) return
        val inbox = inboxCoordinator ?: return
        busyDecision = true
        refusedReason = null
        queuedOffline = false
        decisionError = null
        scope.launch {
            val result = runWorkDecision { inbox.decideWork(workId, kind, note = null, until = until) }
            // The failure's kind and code only: an exception's message may carry more than a log should hold.
            if (result is DecisionResult.Failed) Log.w(TAG_WORK_DETAIL, "work decision failed: " + failureName(result.cause))
            refusedReason = (result as? DecisionResult.Refused)?.reason
            queuedOffline = result is DecisionResult.Queued
            decisionError = if (result is DecisionResult.Failed) decisionFailedFeedback else null
            if (result !is DecisionResult.Failed) onWorkChanged()
            // A decision that went — or that waits in the queue — is followed by a read of what it
            // changed. That the read fails (offline, it always does) says nothing about the decision.
            afterWorkDecision(result) {
                request += 1
                val currentRequest = request
                readAll(currentRequest)
            }
            // The inbox is read again whatever became of the read above: the decision may well have
            // taken a thing out of it, and that is not the task's read to hide.
            if (result !is DecisionResult.Failed) {
                OthersInboxRead.read { inbox.refreshInbox() }.onSuccess { onInboxItemsChanged(it) }
            }
            busyDecision = false
        }
    }

    fun openDeliverablePreview(deliverableId: String, forceRefresh: Boolean = false) {
        busyDeliverableId = deliverableId
        val askedFor = currentWorkId
        scope.launch {
            try {
                val ticket = readPart { resolveDeliverablePreview(deliverableId, forceRefresh) }.getOrNull()
                if (askedFor != currentWorkId) return@launch
                // A link that could not be had (the deliverable is gone, the installation did not
                // answer) is said, not swallowed: the button went quiet for a reason.
                if (ticket != null) {
                    activePreview = ticket
                    previewError = null
                } else {
                    previewError = context.getString(R.string.work_detail_preview_unavailable)
                }
            } finally {
                if (askedFor == currentWorkId) busyDeliverableId = null
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag("task-detail"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.work_detail_title), style = MaterialTheme.typography.labelLarge)
                when {
                    loading && work == null -> {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator()
                            Text(stringResource(R.string.work_detail_loading))
                        }
                    }

                    work == null -> Text(
                        text = errorMessage ?: stringResource(R.string.work_detail_error),
                        color = MaterialTheme.colorScheme.error,
                    )

                    else -> {
                        // A plain local, so what the branches above ruled out stays ruled out;
                        // the return is unreachable — the branch above caught `null`.
                        val read = work ?: return@Column
                        Text(read.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = workStateLabel(read),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        (read.agentName ?: read.agentId)?.takeIf { it.isNotBlank() }?.let { agent ->
                            // The agent is a way in: where it talks, the person goes (INV-2762).
                            val itsConversation = read.conversationId?.takeIf { it.isNotBlank() }
                            Text(
                                text = stringResource(R.string.work_detail_agent, agent),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (itsConversation != null) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = if (itsConversation != null) {
                                    Modifier.clickable { onOpenConversation(itsConversation) }
                                } else {
                                    Modifier
                                },
                            )
                        }
                        read.waitReason?.let { Text(stringResource(R.string.parity_wait, workspaceLabel(it))) }
                        read.waitEndsWhen?.let { Text(stringResource(R.string.parity_end, workspaceLabel(it))) }
                        if (read.waitsOnMe) {
                            Text(
                                text = stringResource(
                                    R.string.work_detail_waits_on_me,
                                    waitKindLabel(read.waitKind),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        read.description?.takeIf { it.isNotBlank() }?.let { request_ ->
                            HorizontalDivider()
                            Text(stringResource(R.string.work_detail_request), style = MaterialTheme.typography.labelLarge)
                            Text(request_, style = MaterialTheme.typography.bodyMedium)
                        }
                        read.summary?.takeIf { it.isNotBlank() }?.let { progress ->
                            HorizontalDivider()
                            Text(stringResource(R.string.work_detail_progress), style = MaterialTheme.typography.labelLarge)
                            Text(progress, style = MaterialTheme.typography.bodyMedium)
                        }

                        // What the inbox offers for this work; a wait alone does not grant a decision.
                        if (offered.isNotEmpty() || queuedOffline || decisionError != null) {
                            HorizontalDivider()
                            DecisionArea(
                                offered = offered,
                                busy = busyDecision,
                                queuedOffline = queuedOffline,
                                decisionError = decisionError,
                                onDecide = ::decide,
                                onAskPutOff = { putOffOpen = true },
                                onAskStop = { stopOpen = true },
                            )
                        }

                        // The server's own refusal, word for word (INV-2762), said whether or not
                        // the task still waits. When it no longer does — someone else decided it
                        // while the buttons were pressed — the buttons are gone, and this sentence
                        // is what says why they went.
                        refusedReason?.let { reason ->
                            Text(
                                text = reason,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("task-refused-reason"),
                            )
                        }

                        // The breakdown: what was made for this hangs under it, each opening its
                        // own detail (INV-2762). A read that did not come back is said to be that,
                        // not a task without sub-tasks.
                        if (breakdownUnavailable && children.isEmpty()) {
                            HorizontalDivider()
                            Text(stringResource(R.string.work_detail_breakdown), style = MaterialTheme.typography.labelLarge)
                            Text(
                                stringResource(R.string.work_detail_breakdown_unavailable),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("task-breakdown-unavailable"),
                            )
                        } else if (children.isNotEmpty()) {
                            HorizontalDivider()
                            Text(
                                stringResource(R.string.work_detail_breakdown),
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.testTag("task-breakdown"),
                            )
                            // Read before, and not read again whole now: both are said.
                            if (breakdownUnavailable) {
                                Text(
                                    stringResource(R.string.work_detail_breakdown_unavailable),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("task-breakdown-unavailable"),
                                )
                            }
                            for (child in children) {
                                WorkNodeRow(node = child, depth = 0, onOpenWork = onOpenWork)
                            }
                        }

                        // Only `work.deliverables[].id` is a deliverable's id (`GET /deliverables/{id}`
                        // takes that one); `deliverableIds` are the work's own local names, shown
                        // as they are, with nothing to open.
                        val localOnly = read.deliverableIds.filterNot { id -> read.deliverables.any { it.id == id } }
                        if (read.deliverables.isNotEmpty() || localOnly.isNotEmpty()) {
                            HorizontalDivider()
                            Text(stringResource(R.string.work_detail_deliverables), style = MaterialTheme.typography.labelLarge)
                            for (deliverable in read.deliverables) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(deliverable.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                    OutlinedButton(
                                        onClick = { openDeliverablePreview(deliverable.id) },
                                        enabled = isOnline && busyDeliverableId != deliverable.id,
                                    ) {
                                        Text(stringResource(R.string.conversation_deliverable_card_preview))
                                    }
                                }
                            }
                            for (name in localOnly) {
                                Text(name, style = MaterialTheme.typography.bodyMedium)
                            }
                            previewError?.let { message ->
                                Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        // The story, read from the top down: the server sends it oldest first
                        // (INV-2762).
                        HorizontalDivider()
                        Text(
                            stringResource(R.string.work_detail_history),
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.testTag("task-history"),
                        )
                        if (historyUnavailable && history.isEmpty()) {
                            // Not "nothing has happened": it did, and this phone could not read it.
                            Text(
                                stringResource(R.string.work_detail_history_unavailable),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("task-history-unavailable"),
                            )
                        } else if (history.isEmpty()) {
                            Text(
                                stringResource(R.string.work_detail_history_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            // Read before, and not read again whole now: both are said.
                            if (historyUnavailable) {
                                Text(
                                    stringResource(R.string.work_detail_history_unavailable),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("task-history-unavailable"),
                                )
                            }
                            for (change in history) {
                                HistoryRow(change = change)
                            }
                        }

                        read.conversationId?.takeIf { it.isNotBlank() }?.let { conversationId ->
                            OutlinedButton(onClick = { onOpenConversation(conversationId) }) {
                                Text(stringResource(R.string.work_detail_open_conversation))
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.work_detail_close)) }
                }
            }
        }
    }

    if (putOffOpen && WorkResolutionKind.PUT_OFF in offered) {
        PutOffDialog(
            onPick = { until ->
                putOffOpen = false
                decide(WorkResolutionKind.PUT_OFF, until)
            },
            onDismiss = { putOffOpen = false },
        )
    }
    if (stopOpen && WorkResolutionKind.STOP in offered) {
        StopConfirmDialog(
            onConfirm = {
                stopOpen = false
                decide(WorkResolutionKind.STOP)
            },
            onDismiss = { stopOpen = false },
            busy = busyDecision,
        )
    }

    activePreview?.let { ticket ->
        DeliverablePreviewDialog(
            ticket = ticket,
            onRefreshTicket = { openDeliverablePreview(ticket.id, forceRefresh = true) },
            // Exactly as the board opens one: a link a browser can reach in a tab, a path on the
            // installation through it; what went wrong is said in the preview itself.
            coordinator = coordinator,
            onOpenExternalUrl = { openOutsideApp(coordinator, ticket, context) { previewError = it } },
            onDismiss = {
                activePreview = null
                previewError = null
            },
            error = previewError,
        )
    }
}

/** The four decision buttons and what came of the last one (INV-2762). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DecisionArea(
    offered: List<WorkResolutionKind>,
    busy: Boolean,
    queuedOffline: Boolean,
    decisionError: String?,
    onDecide: (WorkResolutionKind, String?) -> Unit,
    onAskPutOff: () -> Unit,
    onAskStop: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.testTag("task-decisions"),
        ) {
            if (WorkResolutionKind.COUNT_AS_DONE in offered) {
                Button(onClick = { onDecide(WorkResolutionKind.COUNT_AS_DONE, null) }, enabled = !busy, modifier = Modifier.testTag("task-decide-done")) {
                    Text(WorkResolutionKind.COUNT_AS_DONE.decideText())
                }
            }
            if (WorkResolutionKind.KEEP_OPEN in offered) {
                OutlinedButton(onClick = { onDecide(WorkResolutionKind.KEEP_OPEN, null) }, enabled = !busy, modifier = Modifier.testTag("task-decide-keep-open")) {
                    Text(WorkResolutionKind.KEEP_OPEN.decideText())
                }
            }
            if (WorkResolutionKind.PUT_OFF in offered) {
                OutlinedButton(onClick = onAskPutOff, enabled = !busy, modifier = Modifier.testTag("task-decide-put-off")) {
                    Text(WorkResolutionKind.PUT_OFF.decideText())
                }
            }
            if (WorkResolutionKind.STOP in offered) {
                OutlinedButton(onClick = onAskStop, enabled = !busy, modifier = Modifier.testTag("task-decide-stop-ask")) {
                    Text(WorkResolutionKind.STOP.decideText())
                }
            }
        }
        // Offline: the decision waits in the queue with the answers that went before it.
        if (queuedOffline) {
            Text(
                pluralStringResource(R.plurals.inbox_offline_queue, 1, 1),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        decisionError?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** A sub-task and what was made for it, nested under its parent, each row opening its own detail. */
@Composable
private fun WorkNodeRow(node: WorkNode, depth: Int, onOpenWork: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenWork(node.work.id) }
            .padding(start = (12.dp * depth) + 4.dp, top = 4.dp, bottom = 4.dp)
            .testTag("task-child-${node.work.id}"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = node.work.title,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            text = workStateLabel(node.work),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    for (child in node.children) {
        WorkNodeRow(node = child, depth = depth + 1, onOpenWork = onOpenWork)
    }
}

/** One change of the history: who, when, and what changed (INV-2762). */
@Composable
private fun HistoryRow(change: WorkChange) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // Who: their name, else their id, else the kind itself in this app's words — never the
        // server's own word for it. What is neither a person nor an agent is the installation itself
        // (a reminder, a check, a restart).
        val who = change.byName?.takeIf { it.isNotBlank() }
            ?: change.byId?.takeIf { it.isNotBlank() }
            ?: stringResource(historyWhoRes(change.byKind))
        val moment = runCatching { LocalFormats.moment(LocalContext.current, change.at.toInstant()) }.getOrDefault("")
        val line = listOfNotNull(who, moment.takeIf { it.isNotBlank() }).joinToString(" · ")
        Text(line, style = MaterialTheme.typography.bodySmall)
        change.state?.let { raw ->
            Text(
                stringResource(R.string.work_detail_history_moved_to, historyStateWord(raw)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        change.agentId?.takeIf { it.isNotBlank() }?.let { agentId ->
            Text(
                stringResource(R.string.work_detail_history_handed_to, agentId),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        change.note?.takeIf { it.isNotBlank() }?.let { note ->
            Text(
                note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A history row's moved-to state, as this app says it; a state it was not built with, as sent. */
@Composable
private fun historyStateWord(raw: String): String =
    workStateLabel(state = WorkStateKind.fromWire(raw), waitsOnMe = false)

/** The word for whoever made a change that carries neither a name nor an id (`INV-2762`). */
@StringRes
internal fun historyWhoRes(byKind: String): Int = when (byKind) {
    "person" -> R.string.work_detail_history_by_person
    "agent" -> R.string.work_detail_history_by_agent
    // Not a person and not an agent: the installation itself — a reminder, a check, a restart.
    else -> R.string.work_detail_history_by_system
}

private const val TAG_WORK_DETAIL = "WorkDetail"
