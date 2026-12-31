package com.lumenopen.lumenbox.app.ui

import androidx.annotation.StringRes
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import android.util.Log
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.security.DeviceAuthCapabilityProbe
import com.lumenopen.lumenbox.app.words.buttonTextOrNull
import com.lumenopen.lumenbox.app.words.draftDecisionFailureRes
import com.lumenopen.lumenbox.app.words.stepUpEnvelopeFailureResOrNull
import com.lumenopen.lumenbox.app.words.text
import com.lumenopen.lumenbox.app.words.verb
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApprovalGrantScope
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.inbox.InboxAction
import com.lumenopen.lumenbox.inbox.InboxActions
import com.lumenopen.lumenbox.inbox.InboxDecisionQueuedException
import com.lumenopen.lumenbox.inbox.InboxGroup
import com.lumenopen.lumenbox.inbox.InboxGrouped
import com.lumenopen.lumenbox.inbox.InboxGrouping
import com.lumenopen.lumenbox.inbox.InboxKind
import com.lumenopen.lumenbox.inbox.InboxLanding
import com.lumenopen.lumenbox.inbox.InboxRefusedException
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator.Companion.MAX_OUTBOX_REJECTION_REASON_LENGTH
import com.lumenopen.lumenbox.inbox.ReconnectedInbox
import com.lumenopen.lumenbox.inbox.ApprovalStatus
import com.lumenopen.lumenbox.inbox.expiresWithoutAction
import com.lumenopen.lumenbox.inbox.ToolApprovalDecision
import com.lumenopen.lumenbox.inbox.WorkDecisionRefusedException
import com.lumenopen.lumenbox.inbox.WorkResolutionKind
import com.lumenopen.lumenbox.security.StepUpAuthenticationException
import com.lumenopen.lumenbox.security.StepUpCancelledException
import com.lumenopen.lumenbox.security.StepUpScreenLockRequiredException
import java.time.OffsetDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private class InboxFeedback(
    val message: String,
    val itemId: String? = null,
    val showEnrollScreenLock: Boolean = false,
    val recoverVerification: Boolean = false,
    val queued: Boolean = false,
    val clientMessageId: String? = null,
    val reconnectReadAtDecisionStart: ReconnectedInbox? = null,
)

/**
 * The 「事 › 需要你」 section (`docs/106 §4.2`, `docs/110 §1, §4.4`; INV-2256, grouped since INV-2762):
 * the five groups the Mac names and orders (`InboxGrouping`), one row per thing that waits.
 *
 * - A row is its kind's verb and its own title, then its `detail`, the agent and the deadline, and
 *   a lock when answering needs the identity check first. Its buttons are its item's own `actions`
 *   and nothing else (`InboxActions`); one that offers none is read-only and shows its detail.
 * - Tapping a row opens where the thing waits (`InboxLanding`): its conversation with the card
 *   raised on the dock, or the task's detail — a thing with neither is answered in the row itself.
 * - Tool approvals expose ONLY `once` and `session` (never `"always"`), with the hardware
 *   `BiometricPrompt` when `stepUpRequired == true`; a secret goes into the `FLAG_SECURE`
 *   write-only sheet straight to the vault, never onto local disk or the offline queue.
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
fun NeedsYouInboxSection(
    items: List<InboxDecisionItem>,
    isOnline: Boolean,
    pendingOfflineActions: Int = 0,
    coordinator: NeedsYouInboxCoordinator,
    highlightedInboxId: String? = null,
    onClearHighlightedInboxId: (() -> Unit)? = null,
    onItemsChanged: (List<InboxDecisionItem>) -> Unit,
    onAccessRemoved: (() -> Unit)? = null,
    // INV-2762: an item's agent names its main conversation, for the landing of a row that is with
    // an agent and in no conversation of its own.
    mainConversationOf: (agentId: String) -> String? = { null },
    // INV-2762: where a tapped row opens — its conversation with the card up, or the task's detail.
    onRoutine: (String) -> Unit = {},
    onOpenLanding: (InboxLanding) -> Unit = {},

    // INV-2760: this inbox was read again from the installation — the box over every installation
    // reads the others with it. Only a read calls it; answering a card does not.
    onRefreshed: () -> Unit = {},
    // Something waits on another installation: an empty list here says it is this one that is empty.
    waitsElsewhere: Boolean = false,
    reconnectInboxRead: ReconnectedInbox? = null,
    reviewOrganisationOrigin: String? = null,
    approvalRecovery: ApprovalRecovery? = null,
) {
    val notices by coordinator.approvals.notices.collectAsState()
    val source = remember(coordinator) { coordinator.installationName }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val stepUpCancelledFeedback = stringResource(R.string.inbox_step_up_cancelled)
    val actionFailedFeedback = stringResource(R.string.inbox_action_failed)
    val decisionQueuedFeedback = stringResource(R.string.inbox_decision_queued)
    val syncFailedFeedback = stringResource(R.string.inbox_problem_sync_failed)
    var activeSecretPrompt by remember { mutableStateOf<InboxDecisionItem.SecretPrompt?>(null) }
    var actionFeedback by remember(coordinator) { mutableStateOf<InboxFeedback?>(null) }
    var approvalConfirmed by remember { mutableStateOf(false) }
    var busyItemId by remember { mutableStateOf<String?>(null) }
    // The two decisions that ask a question first (INV-2762): the row opens the dialog, the
    // answer goes to the same work decision the detail makes.
    var putOffRequest by remember { mutableStateOf<InboxDecisionItem?>(null) }
    var stopRequest by remember { mutableStateOf<InboxDecisionItem?>(null) }
    var replyRequest by remember(coordinator) { mutableStateOf<InboxDecisionItem?>(null) }
    val drafts = remember(coordinator) { InboxRowDrafts() }
    val replyAttempts = remember(coordinator) { mutableStateMapOf<String, ReplyAttempt>() }

    LaunchedEffect(items) {
        val itemIds = items.mapTo(mutableSetOf()) { it.id }
        replyAttempts.keys.retainAll(itemIds)
        drafts.answers.keys.retainAll(itemIds)
        drafts.edits.keys.retainAll(itemIds)
    }

    LaunchedEffect(reconnectInboxRead, actionFeedback) {
        val feedback = actionFeedback ?: return@LaunchedEffect
        val read = reconnectInboxRead ?: return@LaunchedEffect
        if (read !== feedback.reconnectReadAtDecisionStart) {
            when {
                feedback.clientMessageId in read.deliveredDecisionIds -> actionFeedback = null
                feedback.clientMessageId == null && feedback.itemId in read.deliveredItemIds -> actionFeedback = null
                feedback.queued && feedback.clientMessageId in read.rejectedDecisionIds ->
                    actionFeedback = InboxFeedback(
                        actionFailedFeedback,
                        itemId = feedback.itemId,
                        clientMessageId = feedback.clientMessageId,
                        reconnectReadAtDecisionStart = read,
                    )
            }
        }
    }

    fun executeDecision(itemId: String, draftDecision: Boolean = false, block: suspend () -> Unit) {
        val reconnectReadAtStart = reconnectInboxRead
        busyItemId = itemId
        actionFeedback = null
        approvalConfirmed = false
        scope.launch {
            try {
                // Made or failed, the list shown is what the cache holds once the attempt is over.
                runInboxDecision(
                    readCached = { coordinator.readCachedItemsOrNull() },
                    onSettled = { cached ->
                        // A secret's sheet closes with its card, a failed attempt included: left
                        // set, a later sync that lists the card again would open it by itself.
                        activeSecretPrompt = promptStillAsked(activeSecretPrompt, cached)
                        onItemsChanged(cached)
                    },
                    attempt = block,
                )
            } catch (err: InboxDecisionQueuedException) {
                actionFeedback = InboxFeedback(
                    decisionQueuedFeedback,
                    itemId = itemId,
                    queued = true,
                    clientMessageId = err.clientMessageId,
                    reconnectReadAtDecisionStart = reconnectReadAtStart,
                )
            } catch (_: StepUpCancelledException) {
                actionFeedback = InboxFeedback(stepUpCancelledFeedback)
            } catch (err: StepUpScreenLockRequiredException) {
                actionFeedback = InboxFeedback(err.problem.text(context), showEnrollScreenLock = true)
            } catch (err: InboxRefusedException) {
                actionFeedback = InboxFeedback(err.reason.text(context))
            } catch (err: WorkDecisionRefusedException) {
                // A decision about work the server refused (INV-2762): its own sentence, as it came.
                actionFeedback = InboxFeedback(err.reason)
            } catch (err: StepUpAuthenticationException) {
                actionFeedback = InboxFeedback(err.problem.text(context))
            } catch (err: ApiEnvelopeException) {
                if (err.envelope.isAccessRemoved) {
                    onAccessRemoved?.invoke()
                } else if (draftDecision) {
                    actionFeedback = InboxFeedback(context.getString(draftDecisionFailureRes(err)), recoverVerification = stepUpEnvelopeFailureResOrNull(err) != null)
                } else {
                    val stepUpRes = stepUpEnvelopeFailureResOrNull(err)
                    actionFeedback = InboxFeedback(
                        if (stepUpRes != null) {
                            context.getString(stepUpRes)
                        } else {
                            context.getString(R.string.inbox_submit_failed, err.envelope.code, err.envelope.error)
                        },
                        recoverVerification = stepUpRes != null,
                    )
                }
            } catch (err: Throwable) {
                if (err is CancellationException) throw err
                Log.w(TAG_INBOX_SECTION, "inbox decision failed: " + failureName(err))
                actionFeedback = InboxFeedback(
                    if (draftDecision) context.getString(draftDecisionFailureRes(err)) else actionFailedFeedback,
                    itemId = itemId,
                    reconnectReadAtDecisionStart = reconnectReadAtStart,
                )
            } finally {
                busyItemId = null
            }
        }
    }

    fun executeDraftDecision(itemId: String, approving: Boolean = false, block: suspend () -> Boolean) {
        val reconnectReadAtStart = reconnectInboxRead
        executeDecision(itemId, draftDecision = true) {
            val delivered = block()
            approvalConfirmed = delivered && approving
            if (!delivered) {
                actionFeedback = InboxFeedback(
                    decisionQueuedFeedback,
                    itemId = itemId,
                    queued = true,
                    reconnectReadAtDecisionStart = reconnectReadAtStart,
                )
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.inbox_title, items.size),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (isOnline) {
                    OutlinedButton(
                        onClick = {
                            val feedbackAtStart = actionFeedback
                            scope.launch {
                                runCatching {
                                    var replayAccepted: Boolean? = null
                                    coordinator.flushPendingDecisions { decisionId, _, accepted ->
                                        if (decisionId == feedbackAtStart?.clientMessageId) replayAccepted = accepted
                                    }
                                    coordinator.refreshInbox()
                                    val refreshed = coordinator.reconcileApprovals(items)
                                    onItemsChanged(refreshed)
                                    if (actionFeedback === feedbackAtStart && feedbackAtStart != null) {
                                        val id = feedbackAtStart.itemId
                                        when {
                                            feedbackAtStart.queued && replayAccepted == false ->
                                                actionFeedback = InboxFeedback(
                                                    actionFailedFeedback,
                                                    itemId = id,
                                                    clientMessageId = feedbackAtStart.clientMessageId,
                                                    reconnectReadAtDecisionStart = feedbackAtStart.reconnectReadAtDecisionStart,
                                                )
                                            (feedbackAtStart.clientMessageId == null || replayAccepted == true) &&
                                                id != null && refreshed.none { it.id == id } -> actionFeedback = null
                                        }
                                    }
                                    onRefreshed()
                                }.onFailure { err ->
                                    if (err is CancellationException) throw err
                                    if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                                        onAccessRemoved?.invoke()
                                    } else {
                                        Log.w(TAG_INBOX_SECTION, "syncing the inbox failed: " + failureName(err))
                                        if (actionFeedback === feedbackAtStart) {
                                            actionFeedback = InboxFeedback(syncFailedFeedback)
                                        }
                                    }
                                }
                            }
                        },
                    ) {
                        Text(stringResource(R.string.inbox_sync))
                    }
                }
            }

            if (pendingOfflineActions > 0) {
                Text(
                    pluralStringResource(R.plurals.inbox_offline_queue, pendingOfflineActions, pendingOfflineActions),
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            actionFeedback?.takeIf { feedback ->
                val notice = notices[feedback.itemId]
                feedback.queued && (notice == null || notice.status == ApprovalStatus.WAITING)
            }?.let { feedback ->
                Text(
                    feedback.message,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            actionFeedback?.takeUnless { it.queued }?.let { feedback ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = feedback.message,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (feedback.recoverVerification) ApprovalRecoveryButton(approvalRecovery)
                        if (feedback.showEnrollScreenLock) {
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        context.startActivity(DeviceAuthCapabilityProbe.buildEnrollScreenLockIntent())
                                    }
                                },
                            ) {
                                Text(stringResource(R.string.inbox_enroll_screen_lock))
                            }
                        }
                    }
                }
            }

            notices.values.lastOrNull()?.let { notice ->
                if (notice.status != ApprovalStatus.WAITING ||
                    actionFeedback?.queued != true || actionFeedback?.itemId != notice.id
                ) ApprovalFeedback(notice)
            }
            if (approvalConfirmed) {
                Text(
                    stringResource(R.string.inbox_approval_confirmed),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            var filter by remember(coordinator, highlightedInboxId) { mutableStateOf(InboxFilter.ALL) }
            val filtered = remember(items, filter) { items.filter(filter::matches) }
            InboxTools(coordinator, filtered.filterNot { it.id in notices }, isOnline && busyItemId == null, filter, { filter = it }, onAccessRemoved, onItemsChanged)
            if (filtered.isEmpty() && items.isNotEmpty()) {
                Text(stringResource(R.string.parity_no_match))
            } else if (items.isEmpty()) {
                Text(
                    if (waitsElsewhere) stringResource(R.string.inbox_empty_here, source.orEmpty()) else stringResource(R.string.inbox_empty),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                // Keep the opened card above other groups so it is visible without searching the list.
                val highlighted = filtered.firstOrNull { it.id == highlightedInboxId }
                if (highlighted != null) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        AssistChip(
                            onClick = { onClearHighlightedInboxId?.invoke() },
                            label = { Text(stringResource(R.string.inbox_deeplink_chip, highlighted.id)) },
                        )
                    }
                }
                val groups = remember(filtered, highlightedInboxId) {
                    val groups = InboxGrouping.grouped(filtered).map { grouped ->
                        if (highlighted == null || grouped.items.firstOrNull { it.id == highlighted.id } == null) {
                            grouped
                        } else {
                            InboxGrouped(
                                grouped.group,
                                listOf(highlighted) + grouped.items.filterNot { it.id == highlighted.id },
                            )
                        }
                    }
                    groups.sortedByDescending { group -> highlighted != null && group.items.firstOrNull()?.id == highlighted.id }
                }
                for ((index, grouped) in groups.withIndex()) {
                    key(grouped.group) {
                    if (index > 0) HorizontalDivider()
                    Text(
                        text = groupedTitle(grouped),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .testTag("inbox-group-${groupTagSuffix(grouped.group)}"),
                    )
                    var visible by remember(coordinator) { mutableStateOf(50) }
                    if (grouped.items.size > visible) {
                        TextButton(onClick = { visible += 50 }) { Text(stringResource(R.string.parity_more)) }
                    }
                    for (item in grouped.items.take(visible)) {
                        key(item.id) {
                        val bringIntoView = if (item.id == highlightedInboxId) {
                            val requester = remember { BringIntoViewRequester() }
                            LaunchedEffect(requester) { requester.bringIntoView() }
                            Modifier.bringIntoViewRequester(requester)
                        } else Modifier
                        item.wire.routineId?.let { routineId ->
                            TextButton(onClick = { onRoutine(routineId) }) { Text(stringResource(R.string.parity_review_routine)) }
                        }
                        InboxGroupRow(
                            drafts = drafts,
                            item = item,
                            busy = busyItemId == item.id || item.id in notices,
                            installationName = source,
                            isOnline = isOnline,
                            mainConversationOf = mainConversationOf,
                            onOpenLanding = onOpenLanding,
                            reviewOrganisationOrigin = reviewOrganisationOrigin,
                            onToolApproval = { decision ->
                                (item as? InboxDecisionItem.ToolApproval)?.let { approval ->
                                    executeDecision(approval.id) {
                                        coordinator.submitToolApproval(approval, decision)
                                    }
                                }
                            },
                            onApproveDraft = {
                                (item as? InboxDecisionItem.OutboxDraft)?.let { draft ->
                                    executeDraftDecision(draft.id, approving = true) {
                                        coordinator.decideOutboxDraft(draft, approveSend = true)
                                    }
                                }
                            },
                            onRejectDraft = { reason ->
                                (item as? InboxDecisionItem.OutboxDraft)?.let { draft ->
                                    executeDraftDecision(draft.id) {
                                        coordinator.decideOutboxDraft(draft, approveSend = false, rejectionReason = reason)
                                    }
                                }
                            },
                            onEditDraft = { newBody ->
                                (item as? InboxDecisionItem.OutboxDraft)?.let { draft ->
                                    executeDraftDecision(draft.id) { coordinator.editOutboxDraft(draft, newBody) }
                                }
                            },
                            onAnswer = { answer, accepted ->
                                executeDecision(item.id) {
                                    coordinator.answer(item, answer)
                                    // Only now, with the answer taken (or put in the queue), is
                                    // the field cleared: a refused answer keeps its words to be
                                    // changed and sent again.
                                    accepted()
                                }
                            },
                            onOpenSecretSheet = { activeSecretPrompt = item as? InboxDecisionItem.SecretPrompt },
                            onDismissItem = {
                                executeDecision(item.id) { coordinator.dismissItem(item) }
                            },
                            onResolveWork = { kind ->
                                val workId = item.workId?.takeIf { it.isNotBlank() } ?: return@InboxGroupRow
                                executeDecision(item.id) {
                                    coordinator.resolveWorkItem(item.id, workId, kind)
                                }
                            },
                            onAskPutOff = { putOffRequest = item },
                            onAskStop = { stopRequest = item },
                            onReviewReply = { replyRequest = item },
                            modifier = bringIntoView,
                        )
                        }
                    }
                    }
                }
            }
        }
    }

    replyRequest?.let { item ->
        key(item.id) {
            InboxReplyDialog(
                item = item,
                coordinator = coordinator,
                isOnline = isOnline,
                pending = replyAttempts[item.id],
                onAttemptChanged = { attempt ->
                    if (attempt == null) replyAttempts.remove(item.id) else replyAttempts[item.id] = attempt
                },
                onDismiss = { replyRequest = null },
                onItemsChanged = onItemsChanged,
                onAccessRemoved = onAccessRemoved,
                onRecovered = { outcome ->
                    actionFeedback = InboxFeedback(context.getString(
                        if (outcome == "sent") R.string.inbox_reply_sent else R.string.inbox_reply_discarded,
                    ))
                    replyRequest = null
                },
            )
        }
    }

    putOffRequest?.let { item ->
        PutOffDialog(
            onPick = { until ->
                putOffRequest = null
                val workId = item.workId?.takeIf { it.isNotBlank() } ?: return@PutOffDialog
                executeDecision(item.id) { coordinator.resolveWorkItem(item.id, workId, WorkResolutionKind.PUT_OFF, until = until) }
            },
            onDismiss = { putOffRequest = null },
        )
    }
    stopRequest?.let { item ->
        StopConfirmDialog(
            onConfirm = {
                stopRequest = null
                val workId = item.workId?.takeIf { it.isNotBlank() } ?: return@StopConfirmDialog
                executeDecision(item.id) { coordinator.resolveWorkItem(item.id, workId, WorkResolutionKind.STOP) }
            },
            onDismiss = { stopRequest = null },
            busy = busyItemId == item.id,
        )
    }

    // A secret is asked for only while its card is in the list (`INV-2584`): one the server stopped
    // asking for is taken out by the attempt that found out, and the sheet closes on it.
    promptStillAsked(activeSecretPrompt, items)?.let { prompt ->
        AskSecretSecureDialog(
            item = prompt,
            busy = busyItemId == prompt.id,
            onDismiss = { activeSecretPrompt = null },
            onSubmitChars = { chars ->
                executeDecision(prompt.id) {
                    coordinator.submitSecretDirectToVault(prompt, chars)
                    activeSecretPrompt = null
                }
            },
        )
    }
}

/** The group's title, as the app says it. */
@Composable
private fun groupedTitle(grouped: InboxGrouped): String = grouped.group.text()

/** The tag a group header answers to, in kebab-case (`inbox-group-answer` and the like). */
private fun groupTagSuffix(group: InboxGroup): String =
    group.name.lowercase()

/**
 * One row of the grouped list (INV-2762): its kind's verb and its title, then its detail, the
 * agent and the deadline, a lock when the identity check comes first — and, below all that, the
 * buttons its item's own `actions` offer, or nothing when it offers none. Tapping the row opens
 * where the thing waits; a thing that waits nowhere else is answered in the row itself.
 */
private class InboxRowDrafts {
    val answers = mutableStateMapOf<String, String>()
    val edits = mutableStateMapOf<String, String>()
}

@Composable
private fun InboxGroupRow(
    installationName: String?,
    drafts: InboxRowDrafts,
    item: InboxDecisionItem,
    busy: Boolean,
    isOnline: Boolean,
    mainConversationOf: (agentId: String) -> String?,
    onOpenLanding: (InboxLanding) -> Unit,
    reviewOrganisationOrigin: String?,
    onToolApproval: (ToolApprovalDecision) -> Unit,
    onApproveDraft: () -> Unit,
    onRejectDraft: (String) -> Unit,
    onEditDraft: (String) -> Unit,
    onAnswer: (String, () -> Unit) -> Unit,
    onOpenSecretSheet: () -> Unit,
    onDismissItem: () -> Unit,
    onResolveWork: (WorkResolutionKind) -> Unit,
    onAskPutOff: () -> Unit,
    onAskStop: () -> Unit,
    onReviewReply: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // A thing with a conversation or a task to open goes there; one with neither is answered here,
    // so its row is not a way somewhere else and does not pretend to be one.
    val landing = InboxLanding.of(item, mainConversationOf)
    val opensElsewhere = landing !is InboxLanding.InPlace
    val rowModifier = if (opensElsewhere) {
        Modifier
            .fillMaxWidth()
            .clickable { onOpenLanding(landing) }
            .testTag("inbox-row-${item.id}")
    } else {
        Modifier
            .fillMaxWidth()
            .testTag("inbox-row-${item.id}")
    }
    Column(
        modifier = modifier.then(rowModifier).padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = rowTitle(item),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (item.stepUpRequired) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = stringResource(R.string.inbox_step_up_chip),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        // What the row says under the title. For an approval that is the action exactly as it will
        // run, which is not its `detail`: so it is the text itself that is looked at before the
        // line is drawn, not the field it may or may not come from.
        val detail = if (item is InboxDecisionItem.ToolApproval && approvalSubject(item) != null) "" else rowDetail(item)
        if (detail.isNotBlank()) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("inbox-row-detail-${item.id}"),
            )
        }
        if (item is InboxDecisionItem.OutboxDraft) {
            // What is to be sent, before it is confirmed (INV-2762): where, to whom and what. The
            // title and the detail need not carry any of it, and consent is asked for all three.
            Text(
                stringResource(R.string.inbox_outbox_title, item.channel),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("inbox-row-outbox-channel-${item.id}"),
            )
            item.recipient?.takeIf { it.isNotBlank() }?.let { recipient ->
                Text(
                    stringResource(R.string.inbox_recipient, recipient),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("inbox-row-outbox-recipient-${item.id}"),
                )
            }
            item.draftBody?.takeIf { it.isNotBlank() }?.let { body ->
                Text(
                    body,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("inbox-row-outbox-body-${item.id}"),
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val agent = if (item is InboxDecisionItem.ToolApproval) null else item.agentName ?: item.agentId
            if (!agent.isNullOrBlank()) {
                Text(agent, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val deadline = if (item is InboxDecisionItem.ToolApproval && item.expiresWithoutAction()) null else formatMomentOrRaw(item.deadline)
            if (deadline != null) {
                if (agent != null) {
                    Text("·", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(deadline, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (item is InboxDecisionItem.ToolApproval) ApprovalContext(item, installationName)
        if (item.wire.kind == "review") {
            ReviewHandoff(item, reviewOrganisationOrigin, landing, onOpenLanding)
        }
        InboxRowActions(
            installationName = installationName,
            drafts = drafts,
            item = item,
            busy = busy,
            isOnline = isOnline,
            onToolApproval = onToolApproval,
            onApproveDraft = onApproveDraft,
            onRejectDraft = onRejectDraft,
            onEditDraft = onEditDraft,
            onAnswer = onAnswer,
            onOpenSecretSheet = onOpenSecretSheet,
            onDismissItem = onDismissItem,
            onResolveWork = onResolveWork,
            onAskPutOff = onAskPutOff,
            onAskStop = onAskStop,
            onReviewReply = onReviewReply,
        )
    }
}

/** The row's first line: the kind's verb and the item's own title; an unknown kind has no verb. */
@Composable
private fun rowTitle(item: InboxDecisionItem): String =
    (item as? InboxDecisionItem.ToolApproval)?.let { approvalSubject(it) } ?: InboxKind.of(item.wire.kind).verb()?.let { verb ->
        stringResource(R.string.inbox_row_title, verb, item.summary)
    } ?: item.summary

/**
 * What the row says under the title: for an approval, the action exactly as it will run; for a
 * secret, what it is for — said on the row, before anything is typed into it, not only in the sheet.
 */
internal fun rowDetail(item: InboxDecisionItem): String = when (item) {
    is InboxDecisionItem.ToolApproval -> item.description
    is InboxDecisionItem.SecretPrompt -> item.detail.ifBlank { item.hint.orEmpty() }
    else -> item.detail
}

/**
 * The word on a row's stop button (`INV-2762`): a proposal to end the work says it stops the
 * task; a run that stopped and wants a person says only "stop".
 */
@StringRes
internal fun stopLabel(kind: String): Int =
    if (kind == "close-proposal") R.string.inbox_stop_task else R.string.inbox_stop

/**
 * The deadline as this phone writes a moment; the text as it came when it is not a moment. The
 * task list reads its `due` through the same helper (`INV-2762`).
 */
@Composable
internal fun formatMomentOrRaw(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    return runCatching { LocalFormats.moment(LocalContext.current, OffsetDateTime.parse(raw).toInstant()) }
        .getOrNull()
        ?: raw
}

/**
 * The buttons a row offers: its item's own `actions`, in their order, each answered the way the
 * contract says (`InboxActions`). A notice — `decision: false` — and an item whose actions are all
 * unknown stand here with nothing, read-only.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InboxRowActions(
    installationName: String?,
    drafts: InboxRowDrafts,
    item: InboxDecisionItem,
    busy: Boolean,
    isOnline: Boolean,
    onToolApproval: (ToolApprovalDecision) -> Unit,
    onApproveDraft: () -> Unit,
    onRejectDraft: (String) -> Unit,
    onEditDraft: (String) -> Unit,
    onAnswer: (String, () -> Unit) -> Unit,
    onOpenSecretSheet: () -> Unit,
    onDismissItem: () -> Unit,
    onResolveWork: (WorkResolutionKind) -> Unit,
    onAskPutOff: () -> Unit,
    onAskStop: () -> Unit,
    onReviewReply: () -> Unit,
) {
    val offered = InboxActions.offered(item)
    if (offered.isEmpty()) return
    // Only a decision about work that is known here may be made from the row; without the work's
    // id there is nothing to decide about, so those buttons do not stand.
    val workId = item.workId?.takeIf { it.isNotBlank() }
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("inbox-row-actions-${item.id}"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (action in offered) {
            when (action) {
                InboxAction.ALLOW -> if (item is InboxDecisionItem.ToolApproval) {
                    if (ApprovalGrantScope.ONCE.wireName in item.scopes) {
                        Button(onClick = { onToolApproval(ToolApprovalDecision.Allow(ApprovalGrantScope.ONCE)) }, enabled = !busy) {
                            Text(if (item.stepUpRequired) stringResource(R.string.inbox_allow_once_step_up) else stringResource(R.string.inbox_allow_once))
                        }
                    }
                    if (ApprovalGrantScope.SESSION.wireName in item.scopes) {
                        RepeatApprovalButton(item, installationName, enabled = !busy, onDecision = onToolApproval)
                    }
                }

                InboxAction.DENY -> if (item is InboxDecisionItem.ToolApproval) {
                    OutlinedButton(onClick = { onToolApproval(ToolApprovalDecision.Deny()) }, enabled = !busy) {
                        Text(stringResource(R.string.inbox_refuse))
                    }
                }

                InboxAction.ANSWER -> AnswerInRow(drafts.answers, item = item, busy = busy, onAnswer = onAnswer)

                InboxAction.APPROVE -> if (item is InboxDecisionItem.OutboxDraft) {
                    Button(onClick = onApproveDraft, enabled = !busy) {
                        Text(if (item.stepUpRequired) stringResource(R.string.inbox_confirm_sending_step_up) else stringResource(R.string.inbox_confirm_sending))
                    }
                }

                InboxAction.REJECT -> if (item is InboxDecisionItem.OutboxDraft) {
                    var rejecting by remember(item.id) { mutableStateOf(false) }
                    RejectDraftButton(enabled = !busy, onClick = { rejecting = true })
                    if (rejecting) {
                        RejectDraftDialog(
                            enabled = !busy,
                            onDismiss = { rejecting = false },
                            onReject = onRejectDraft,
                        )
                    }
                }

                InboxAction.EDIT -> if (item is InboxDecisionItem.OutboxDraft) {
                    EditInRow(drafts.edits, item = item, busy = busy, onEditDraft = onEditDraft)
                }

                InboxAction.SAVE -> if (item is InboxDecisionItem.SecretPrompt) {
                    Button(onClick = onOpenSecretSheet, enabled = !busy && isOnline) {
                        Text(if (isOnline) stringResource(R.string.inbox_secret_enter) else stringResource(R.string.inbox_secret_offline))
                    }
                }

                InboxAction.DISMISS -> OutlinedButton(onClick = onDismissItem, enabled = !busy) {
                    Text(InboxAction.DISMISS.buttonTextOrNull().orEmpty())
                }

                InboxAction.DONE -> if (workId != null) {
                    Button(onClick = { onResolveWork(WorkResolutionKind.COUNT_AS_DONE) }, enabled = !busy) {
                        Text(stringResource(R.string.inbox_count_as_done))
                    }
                }

                InboxAction.KEEP_OPEN -> if (workId != null) {
                    OutlinedButton(onClick = { onResolveWork(WorkResolutionKind.KEEP_OPEN) }, enabled = !busy) {
                        Text(stringResource(R.string.inbox_keep_open))
                    }
                }

                InboxAction.PUT_OFF -> if (workId != null) {
                    OutlinedButton(onClick = onAskPutOff, enabled = !busy) {
                        Text(stringResource(R.string.inbox_put_off))
                    }
                }

                InboxAction.STOP -> if (workId != null) {
                    OutlinedButton(onClick = onAskStop, enabled = !busy) {
                        Text(stringResource(stopLabel(item.wire.kind)))
                    }
                }

                InboxAction.READ_REPLY -> OutlinedButton(onClick = onReviewReply, enabled = !busy) {
                    Text(stringResource(R.string.inbox_reply_review))
                }
            }
        }
    }
}

/**
 * The answer a row takes in place (INV-2762): a question's own options as buttons, and — for a
 * question or anything else that offers `answer` — a field and its way out. The field is cleared
 * only once the answer was taken, through [onAnswer]'s second argument; an answer the installation
 * refused keeps its words where they were typed.
 */
@Composable
private fun AnswerInRow(values: MutableMap<String, String>, item: InboxDecisionItem, busy: Boolean, onAnswer: (String, () -> Unit) -> Unit) {
    val text = values[item.id] ?: ""
    val options = (item as? InboxDecisionItem.Question)?.options.orEmpty()
    for (option in options) {
        OutlinedButton(onClick = { onAnswer(option) {} }, enabled = !busy) {
            Text(option)
        }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { values[item.id] = it },
        placeholder = { Text(stringResource(R.string.inbox_reply_placeholder)) },
        singleLine = true,
        enabled = !busy,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("inbox-row-answer-${item.id}"),
    )
    Button(
        onClick = { onAnswer(text) { values.remove(item.id) } },
        enabled = !busy && text.isNotBlank(),
        modifier = Modifier.testTag("inbox-row-answer-submit-${item.id}"),
    ) {
        Text(stringResource(R.string.inbox_row_answer_submit))
    }
}

/** Rewrites a draft where it stands (`InboxAnswer { action: edit }`), then it goes. */
@Composable
private fun EditInRow(values: MutableMap<String, String>, item: InboxDecisionItem.OutboxDraft, busy: Boolean, onEditDraft: (String) -> Unit) {
    val text = values[item.id] ?: item.draftBody.orEmpty()
    OutlinedTextField(
        value = text,
        onValueChange = { values[item.id] = it },
        placeholder = { Text(stringResource(R.string.inbox_reply_placeholder)) },
        singleLine = true,
        enabled = !busy,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("inbox-row-edit-${item.id}"),
    )
    Button(
        onClick = { onEditDraft(text) },
        enabled = !busy && text.isNotBlank(),
        modifier = Modifier.testTag("inbox-row-edit-submit-${item.id}"),
    ) {
        Text(InboxAction.EDIT.buttonTextOrNull().orEmpty())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ToolApprovalCard(
    item: InboxDecisionItem.ToolApproval,
    busy: Boolean,
    onDecision: (ToolApprovalDecision) -> Unit,
    installationName: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            approvalSubject(item) ?: stringResource(R.string.inbox_tool_approval_title, item.toolName),
            style = MaterialTheme.typography.titleSmall,
        )
        if (item.stepUpRequired) {
            Text(
                stringResource(R.string.inbox_step_up_chip),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // `approval.description`: the action exactly as it will run — what consent is given to.
        if (approvalSubject(item) == null) Text(item.description, style = MaterialTheme.typography.bodyMedium)
        ApprovalContext(item, installationName)
        // Only `once` or `session` are ever asked for — never "always" — and only those the item offers.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (item.may("allow") && ApprovalGrantScope.ONCE.wireName in item.scopes) {
                Button(
                    onClick = { onDecision(ToolApprovalDecision.Allow(ApprovalGrantScope.ONCE)) },
                    enabled = !busy,
                ) {
                    Text(if (item.stepUpRequired) stringResource(R.string.inbox_allow_once_step_up) else stringResource(R.string.inbox_allow_once))
                }
            }
            if (item.may("allow") && ApprovalGrantScope.SESSION.wireName in item.scopes) {
                RepeatApprovalButton(item, installationName, enabled = !busy, onDecision = onDecision)
            }
            if (item.may("deny")) {
                OutlinedButton(
                    onClick = { onDecision(ToolApprovalDecision.Deny()) },
                    enabled = !busy,
                ) {
                    Text(stringResource(R.string.inbox_refuse))
                }
            }
        }
        if (item.actions.isEmpty()) {
            Text(stringResource(R.string.inbox_handle_on_page), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun RepeatApprovalButton(
    item: InboxDecisionItem.ToolApproval,
    installationName: String?,
    enabled: Boolean,
    onDecision: (ToolApprovalDecision) -> Unit,
) {
    var confirming by remember(item.id, item.description, enabled) { mutableStateOf(false) }
    OutlinedButton(onClick = { confirming = true }, enabled = enabled) {
        Text(stringResource(R.string.inbox_allow_repeats))
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.inbox_allow_repeats_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    installationName?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
                    Text(stringResource(R.string.inbox_allow_repeats_body))
                    Text(stringResource(R.string.inbox_allow_repeats_lifetime))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (confirming) {
                        confirming = false
                        onDecision(ToolApprovalDecision.Allow(ApprovalGrantScope.SESSION))
                    }
                }) {
                    Text(stringResource(R.string.inbox_allow_repeats_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) {
                    Text(stringResource(R.string.pairing_cancel))
                }
            },
        )
    }
}

@Composable
internal fun SecretPromptCard(
    item: InboxDecisionItem.SecretPrompt,
    busy: Boolean,
    isOnline: Boolean,
    onOpenSecureSheet: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.inbox_secret_request_title, item.secretName), style = MaterialTheme.typography.titleSmall)
        // `secret.description`: what the agent says it is for.
        Text(item.hint ?: item.summary, style = MaterialTheme.typography.bodyMedium)
        item.detail.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
        if (item.may("save")) {
            Button(
                onClick = onOpenSecureSheet,
                enabled = !busy && isOnline,
            ) {
                Text(if (isOnline) stringResource(R.string.inbox_secret_enter) else stringResource(R.string.inbox_secret_offline))
            }
        } else {
            Text(stringResource(R.string.inbox_handle_on_page_admin), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun OutboxDraftCard(
    item: InboxDecisionItem.OutboxDraft,
    busy: Boolean,
    onApprove: () -> Unit,
    onOpenRejectDialog: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.inbox_outbox_title, item.channel), style = MaterialTheme.typography.titleSmall)
        Text(item.summary, style = MaterialTheme.typography.bodyMedium)
        item.recipient?.takeIf { it.isNotBlank() }?.let {
            Text(stringResource(R.string.inbox_recipient, it), style = MaterialTheme.typography.bodySmall)
        }
        item.draftBody?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (item.may("approve")) {
                Button(onClick = onApprove, enabled = !busy) {
                    Text(if (item.stepUpRequired) stringResource(R.string.inbox_confirm_sending_step_up) else stringResource(R.string.inbox_confirm_sending))
                }
            }
            if (item.may("reject")) {
                RejectDraftButton(enabled = !busy, onClick = onOpenRejectDialog)
            }
        }
    }
}

@Composable
private fun RejectDraftButton(enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled) {
        Text(stringResource(R.string.inbox_refuse_sending))
    }
}

@Composable
internal fun RejectDraftDialog(enabled: Boolean, onDismiss: () -> Unit, onReject: (String) -> Unit) {
    var reason by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.inbox_refuse_sending)) },
        text = {
            OutlinedTextField(
                value = reason,
                onValueChange = {
                    if (it.codePointCount(0, it.length) <= MAX_OUTBOX_REJECTION_REASON_LENGTH) reason = it
                },
                label = { Text(stringResource(R.string.inbox_rejection_reason)) },
                supportingText = { Text(stringResource(R.string.inbox_problem_rejection_reason_too_long)) },
                maxLines = 4,
                modifier = Modifier.fillMaxWidth().testTag("outbox-rejection-reason"),
            )
        },
        confirmButton = {
            Button(
                enabled = enabled && reason.isNotBlank(),
                onClick = {
                    onDismiss()
                    onReject(reason.trim())
                },
            ) {
                Text(stringResource(R.string.inbox_refuse))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.pairing_cancel))
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuestionCard(
    item: InboxDecisionItem.Question,
    busy: Boolean,
    onSubmitAnswer: (String) -> Unit,
    draft: String? = null,
    onDraftChange: ((String) -> Unit)? = null,
    onTypingChange: ((Boolean) -> Unit)? = null,
) {
    // A caller that keeps the answer outside the card (the need dock, which may put the card away
    // while the keyboard is up) passes [draft]; anyone else keeps it here.
    var ownText by remember(item.id) { mutableStateOf("") }
    val freeText = draft ?: ownText
    fun setFreeText(text: String) {
        if (onDraftChange != null) onDraftChange(text) else ownText = text
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.inbox_question_title), style = MaterialTheme.typography.titleSmall)
        Text(item.summary, style = MaterialTheme.typography.bodyMedium)
        if (item.options.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (option in item.options) {
                    OutlinedButton(
                        onClick = { onSubmitAnswer(option) },
                        enabled = !busy,
                    ) {
                        Text(option)
                    }
                }
            }
        }
        if (item.allowFreeText) {
            OutlinedTextField(
                value = freeText,
                onValueChange = { setFreeText(it) },
                placeholder = { Text(stringResource(R.string.inbox_reply_placeholder)) },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { onTypingChange?.invoke(it.isFocused) },
            )
            Button(
                onClick = { onSubmitAnswer(freeText) },
                enabled = !busy && freeText.isNotBlank(),
            ) {
                Text(stringResource(R.string.inbox_submit_answer))
            }
            // The field leaving the screen takes the keyboard with it: whoever kept the card open
            // for the typing is told the typing is over.
            DisposableEffect(Unit) { onDispose { onTypingChange?.invoke(false) } }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CloseProposalCard(
    item: InboxDecisionItem.CloseProposal,
    busy: Boolean,
    onResolve: (WorkResolutionKind) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.inbox_close_title), style = MaterialTheme.typography.titleSmall)
        Text(item.summary, style = MaterialTheme.typography.bodyMedium)
        // Only the decisions the server says may be made here (`WorkDecision.decision`).
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (item.may(WorkResolutionKind.COUNT_AS_DONE.wireName)) {
                Button(onClick = { onResolve(WorkResolutionKind.COUNT_AS_DONE) }, enabled = !busy) {
                    Text(stringResource(R.string.inbox_count_as_done))
                }
            }
            if (item.may(WorkResolutionKind.KEEP_OPEN.wireName)) {
                OutlinedButton(onClick = { onResolve(WorkResolutionKind.KEEP_OPEN) }, enabled = !busy) {
                    Text(stringResource(R.string.inbox_keep_open))
                }
            }
            if (item.may(WorkResolutionKind.PUT_OFF.wireName)) {
                OutlinedButton(onClick = { onResolve(WorkResolutionKind.PUT_OFF) }, enabled = !busy) {
                    Text(stringResource(R.string.inbox_put_off))
                }
            }
            if (item.may(WorkResolutionKind.STOP.wireName)) {
                OutlinedButton(onClick = { onResolve(WorkResolutionKind.STOP) }, enabled = !busy) {
                    Text(stringResource(R.string.inbox_stop_task))
                }
            }
        }
        if (item.actions.isEmpty() || item.workId == null) {
            Text(stringResource(R.string.inbox_handle_on_page), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExceptionRecoveryCard(
    item: InboxDecisionItem.ExceptionRecovery,
    busy: Boolean,
    onResolve: (WorkResolutionKind) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val codeSuffix = item.errorCode?.let { " ($it)" }.orEmpty()
        Text(stringResource(R.string.inbox_exception_title, codeSuffix), style = MaterialTheme.typography.titleSmall)
        Text(item.summary, style = MaterialTheme.typography.bodyMedium)
        item.detail.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
        // The server offers no "retry" from a phone: the run is put off or stopped here, or resumed on the page.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (item.may(WorkResolutionKind.PUT_OFF.wireName)) {
                OutlinedButton(onClick = { onResolve(WorkResolutionKind.PUT_OFF) }, enabled = !busy) {
                    Text(stringResource(R.string.inbox_put_off))
                }
            }
            if (item.may(WorkResolutionKind.STOP.wireName)) {
                OutlinedButton(onClick = { onResolve(WorkResolutionKind.STOP) }, enabled = !busy) {
                    Text(stringResource(R.string.inbox_stop))
                }
            }
        }
        if (item.actions.isEmpty() || item.workId == null) {
            Text(stringResource(R.string.inbox_handle_on_page), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * A kind this phone does not know, read-only (INV-2762): its own title and its detail, and
 * nothing to press. What offers nothing to do here says what it is; it does not send the person
 * somewhere else.
 */
@Composable
internal fun ReadOnlyOtherCard(item: InboxDecisionItem) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(item.summary, style = MaterialTheme.typography.titleSmall)
            Text(item.detail, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * Write-only `AskSecret` dialog protected with `WindowManager.LayoutParams.FLAG_SECURE`
 * (`docs/106 §4.2`, `docs/110 §4.4`, INV-2256) so screenshots, screen recordings, and Recents
 * thumbnails never capture the secret value.
 */
@Composable
internal fun AskSecretSecureDialog(
    item: InboxDecisionItem.SecretPrompt,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSubmitChars: (CharArray) -> Unit,
) {
    val context = LocalContext.current
    var secretInput by remember(item.id) { mutableStateOf("") }

    // Apply FLAG_SECURE to the host Activity window for the entire lifetime of the dialog
    DisposableEffect(context) {
        val activityWindow = context.findActivity()?.window
        val hadSecureBefore = activityWindow != null &&
            (activityWindow.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        activityWindow?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            secretInput = ""
            if (!hadSecureBefore) {
                activityWindow?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    Dialog(
        onDismissRequest = {
            if (!busy) {
                secretInput = ""
                onDismiss()
            }
        },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = false),
    ) {
        // Also apply FLAG_SECURE directly on the Dialog's own window surface!
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(dialogWindow) {
            dialogWindow?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose {
                dialogWindow?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.inbox_secret_dialog_title, item.secretName), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.inbox_secret_dialog_explanation),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(item.summary, style = MaterialTheme.typography.bodyMedium)

                OutlinedTextField(
                    value = secretInput,
                    onValueChange = { secretInput = it },
                    label = { Text(item.secretName) },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = {
                            secretInput = ""
                            onDismiss()
                        },
                        enabled = !busy,
                        modifier = Modifier.padding(end = 8.dp),
                    ) {
                        Text(stringResource(R.string.pairing_cancel))
                    }
                    Button(
                        onClick = {
                            val chars = secretInput.toCharArray()
                            secretInput = ""
                            onSubmitChars(chars)
                        },
                        enabled = !busy && secretInput.isNotEmpty(),
                    ) {
                        Text(stringResource(R.string.inbox_save_to_vault))
                    }
                }
            }
        }
    }
}

private const val TAG_INBOX_SECTION = "NeedsYouInboxSection"

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
