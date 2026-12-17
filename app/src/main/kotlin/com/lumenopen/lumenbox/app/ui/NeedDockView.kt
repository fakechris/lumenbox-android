package com.lumenopen.lumenbox.app.ui

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.security.DeviceAuthCapabilityProbe
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.conversation.AgentWork
import com.lumenopen.lumenbox.conversation.WorkItemSummary
import com.lumenopen.lumenbox.conversation.WorkStateKind
import com.lumenopen.lumenbox.inbox.InboxDecisionQueuedException
import com.lumenopen.lumenbox.inbox.InboxRefusedException
import com.lumenopen.lumenbox.inbox.NeedDockLayout
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.ToolApprovalDecision
import com.lumenopen.lumenbox.inbox.WorkDecisionRefusedException
import com.lumenopen.lumenbox.inbox.WorkResolutionKind
import com.lumenopen.lumenbox.app.words.draftDecisionFailureRes
import com.lumenopen.lumenbox.app.words.stepUpEnvelopeFailureResOrNull
import com.lumenopen.lumenbox.app.words.text
import com.lumenopen.lumenbox.security.StepUpAuthenticationException
import com.lumenopen.lumenbox.security.StepUpCancelledException
import com.lumenopen.lumenbox.security.StepUpScreenLockRequiredException
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.OffsetDateTime

/**
 * One inbox item's card and buttons, exactly as `Needs you` draws it (INV-2761): the list and a
 * conversation's need dock both render through here, so the buttons exist once and follow the
 * item's own `actions` rather than its kind.
 */
@Composable
internal fun InboxDecisionCard(
    item: InboxDecisionItem,
    busy: Boolean,
    isOnline: Boolean,
    onToolApproval: (ToolApprovalDecision) -> Unit,
    onOpenSecretSheet: () -> Unit,
    onApproveDraft: () -> Unit,
    onOpenRejectDraftDialog: () -> Unit,
    onAnswer: (String) -> Unit,
    onResolveWork: (WorkResolutionKind) -> Unit,
    answerDraft: String? = null,
    onAnswerDraftChange: ((String) -> Unit)? = null,
    onAnswerTypingChange: ((Boolean) -> Unit)? = null,
) {
    when (item) {
        is InboxDecisionItem.ToolApproval -> ToolApprovalCard(item = item, busy = busy, onDecision = onToolApproval)
        is InboxDecisionItem.SecretPrompt -> SecretPromptCard(
            item = item,
            busy = busy,
            isOnline = isOnline,
            onOpenSecureSheet = onOpenSecretSheet,
        )
        is InboxDecisionItem.OutboxDraft ->
            OutboxDraftCard(item = item, busy = busy, onApprove = onApproveDraft, onOpenRejectDialog = onOpenRejectDraftDialog)
        is InboxDecisionItem.Question -> QuestionCard(
            item = item,
            busy = busy,
            onSubmitAnswer = onAnswer,
            draft = answerDraft,
            onDraftChange = onAnswerDraftChange,
            onTypingChange = onAnswerTypingChange,
        )
        is InboxDecisionItem.CloseProposal -> CloseProposalCard(item = item, busy = busy, onResolve = onResolveWork)
        is InboxDecisionItem.ExceptionRecovery -> ExceptionRecoveryCard(item = item, busy = busy, onResolve = onResolveWork)
        is InboxDecisionItem.Other -> ReadOnlyOtherCard(item = item)
    }
}

/**
 * The need dock of a conversation (INV-2761): the tightest of what waits in this conversation,
 * pinned above the composer and outside what scrolls. Which item, and how tall the dock stands, are
 * `:core`'s (`NeedDock`, `NeedDockLayout`); this only draws it and answers through the same
 * coordinator the `Needs you` list answers through.
 *
 * - [layout] comes from `NeedDockLayout.resolve`: with the keyboard up the dock is one line, folded
 *   it is two, opened it holds the whole card inside a share of the height on show.
 * - [opened] is whether the person opened the card; the keyboard puts it away for now without
 *   undoing it — unless the keyboard is up for the card's own answer field, in which case the card
 *   stays and [answerDraft] keeps what is being typed.
 *
 * It is drawn as one card standing on the page rather than as a band of the page: a rounded
 * container with its own edge and shadow, a badge that says what it is, one primary action and the
 * way out beside it.
 */
@Composable
internal fun ConversationNeedDock(
    item: InboxDecisionItem?,
    layout: NeedDockLayout.Layout,
    opened: Boolean,
    onOpenedChange: (Boolean) -> Unit,
    isOnline: Boolean,
    coordinator: NeedsYouInboxCoordinator,
    onItemsChanged: (List<InboxDecisionItem>) -> Unit,
    onSeeInNeedsYou: (String) -> Unit,
    onRequestKeyboardDown: () -> Unit,
    onAccessRemoved: (() -> Unit)? = null,
    // INV-2584: the sentence of a failure about a card that is gone from the cache. The dock leaves
    // with its card, so the page says it instead — a card that left after "save" must not look saved.
    onCardGoneFeedback: (String) -> Unit = {},
    answerDraft: String? = null,
    onAnswerDraftChange: ((String) -> Unit)? = null,
    onAnswerTypingChange: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (item == null || layout.dock == NeedDockLayout.Height.NONE) return

    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var busyItemId by remember { mutableStateOf<String?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var showEnrollScreenLockCta by remember { mutableStateOf(false) }
    var activeSecretPrompt by remember { mutableStateOf<InboxDecisionItem.SecretPrompt?>(null) }
    var rejectingDraft by remember(item.id) { mutableStateOf(false) }

    val cancelledText = stringResource(R.string.need_dock_step_up_cancelled)
    val failedText = stringResource(R.string.need_dock_action_failed)

    val queuedText = stringResource(R.string.inbox_decision_queued)

    fun execute(itemId: String, draftDecision: Boolean = false, block: suspend () -> Unit) {
        busyItemId = itemId
        feedback = null
        showEnrollScreenLockCta = false
        var settled: List<InboxDecisionItem>? = null
        scope.launch {
            try {
                // Made or failed, the list shown is what the cache holds once the attempt is over.
                runInboxDecision(
                    readCached = { coordinator.readCachedItemsOrNull() },
                    onSettled = { cached ->
                        settled = cached
                        // A prompt closes with its card (`INV-2584`): the dock may be showing another
                        // card of this conversation by now, and the one that left cannot be answered again.
                        activeSecretPrompt = promptStillAsked(activeSecretPrompt, cached)
                        onItemsChanged(cached)
                    },
                    attempt = block,
                )
            } catch (_: InboxDecisionQueuedException) {
                feedback = if (draftDecision) queuedText else failedText
            } catch (_: StepUpCancelledException) {
                feedback = cancelledText
            } catch (err: StepUpScreenLockRequiredException) {
                feedback = err.problem.text(context)
                showEnrollScreenLockCta = true
            } catch (err: InboxRefusedException) {
                feedback = err.reason.text(context)
            } catch (err: WorkDecisionRefusedException) {
                // A decision about work the server refused (INV-2762): its own sentence, as it came.
                feedback = err.reason
            } catch (err: StepUpAuthenticationException) {
                feedback = err.problem.text(context)
            } catch (err: ApiEnvelopeException) {
                if (err.envelope.isAccessRemoved) {
                    onAccessRemoved?.invoke()
                } else if (draftDecision) {
                    feedback = context.getString(draftDecisionFailureRes(err))
                } else {
                    val stepUpRes = stepUpEnvelopeFailureResOrNull(err)
                    feedback = if (stepUpRes != null) {
                        context.getString(stepUpRes)
                    } else {
                        context.getString(
                            R.string.need_dock_submit_failed,
                            err.envelope.code,
                            err.envelope.error,
                        )
                    }
                }
            } catch (err: Throwable) {
                Log.w(TAG_NEED_DOCK, "need dock decision failed: " + failureName(err))
                if (err is CancellationException) throw err
                feedback = if (draftDecision) context.getString(draftDecisionFailureRes(err)) else failedText
            } finally {
                busyItemId = null
                sentenceForAGoneCard(itemId, settled, feedback)?.let { message ->
                    feedback = null
                    showEnrollScreenLockCta = false
                    onCardGoneFeedback(message)
                }
            }
        }
    }

    fun executeDraftDecision(itemId: String, block: suspend () -> Boolean) {
        execute(itemId, draftDecision = true) {
            if (!block()) feedback = queuedText
        }
    }

    val busy = busyItemId == item.id
    val factText = when {
        item.stepUpRequired -> stringResource(R.string.need_dock_fact_identity)
        !item.deadline.isNullOrBlank() -> stringResource(R.string.need_dock_fact_deadline, formatDockDeadline(context, item.deadline))
        item.detail.isNotBlank() -> item.detail
        else -> null
    }

    // The whole dock — card, feedback and buttons — stands inside its share of what is left once
    // the keyboard has its room.
    val density = LocalDensity.current
    val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp() }
    val dockAtMost = NeedDockLayout.openAtMost(
        (LocalConfiguration.current.screenHeightDp - imeBottomDp.value.toInt()).coerceAtLeast(0)
    ).dp

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .heightIn(max = dockAtMost)
            .testTag("need-dock"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (layout.dock) {
                NeedDockLayout.Height.LINE -> Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onOpenedChange(true)
                            onRequestKeyboardDown()
                        },
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DockBadge(icon = Icons.Outlined.Notifications, contentDescription = null)
                    Text(
                        text = item.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.need_dock_expand),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }

                NeedDockLayout.Height.FOLDED -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        DockBadge(icon = Icons.Outlined.Notifications, contentDescription = null)
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = item.summary,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            factText?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalButton(
                            onClick = { onOpenedChange(true) },
                            modifier = Modifier.testTag("need-dock-expand"),
                        ) {
                            Text(stringResource(R.string.need_dock_expand))
                        }
                        TextButton(onClick = { onSeeInNeedsYou(item.id) }) {
                            Text(stringResource(R.string.need_dock_see_in_needs_you))
                        }
                    }
                }

                NeedDockLayout.Height.OPEN -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DockBadge(icon = Icons.Outlined.Notifications, contentDescription = null)
                        Text(
                            text = stringResource(R.string.need_dock_pin_needs_you),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { onOpenedChange(false) },
                            modifier = Modifier.testTag("need-dock-collapse"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.KeyboardArrowUp,
                                contentDescription = stringResource(R.string.need_dock_collapse),
                            )
                        }
                    }
                    // The card takes what the header, the feedback and the way out leave it, and
                    // scrolls inside that.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        InboxDecisionCard(
                            item = item,
                            busy = busy,
                            isOnline = isOnline,
                            onToolApproval = { decision ->
                                (item as? InboxDecisionItem.ToolApproval)?.let { approval ->
                                    execute(item.id) { coordinator.submitToolApproval(approval, decision) }
                                }
                            },
                            onOpenSecretSheet = { activeSecretPrompt = item as? InboxDecisionItem.SecretPrompt },
                            onApproveDraft = {
                                (item as? InboxDecisionItem.OutboxDraft)?.let { draft ->
                                    executeDraftDecision(item.id) { coordinator.decideOutboxDraft(draft, approveSend = true) }
                                }
                            },
                            onOpenRejectDraftDialog = { rejectingDraft = true },
                            onAnswer = { answer ->
                                (item as? InboxDecisionItem.Question)?.let { question ->
                                    execute(item.id) { coordinator.answerQuestion(question, answer) }
                                }
                            },
                            onResolveWork = { kind ->
                                execute(item.id) { coordinator.resolveWorkItem(item.id, item.workId.orEmpty(), kind) }
                            },
                            answerDraft = answerDraft,
                            onAnswerDraftChange = onAnswerDraftChange,
                            onAnswerTypingChange = onAnswerTypingChange,
                        )
                    }
                    feedback?.let { message ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = message,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (showEnrollScreenLockCta) {
                                    OutlinedButton(
                                        onClick = {
                                            runCatching {
                                                context.startActivity(DeviceAuthCapabilityProbe.buildEnrollScreenLockIntent())
                                            }
                                        },
                                    ) {
                                        Text(stringResource(R.string.need_dock_enroll_screen_lock))
                                    }
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = { onSeeInNeedsYou(item.id) }) {
                            Text(stringResource(R.string.need_dock_see_in_needs_you))
                        }
                    }
                }

                NeedDockLayout.Height.NONE -> Unit
            }
        }
    }

    if (rejectingDraft && item is InboxDecisionItem.OutboxDraft && item.may("reject")) {
        RejectDraftDialog(
            enabled = !busy,
            onDismiss = { rejectingDraft = false },
            onReject = { reason ->
                executeDraftDecision(item.id) { coordinator.decideOutboxDraft(item, approveSend = false, rejectionReason = reason) }
            },
        )
    }

    activeSecretPrompt?.let { prompt ->
        AskSecretSecureDialog(
            item = prompt,
            busy = busyItemId == prompt.id,
            onDismiss = { activeSecretPrompt = null },
            onSubmitChars = { chars ->
                execute(prompt.id) {
                    coordinator.submitSecretDirectToVault(prompt, chars)
                    activeSecretPrompt = null
                }
            },
        )
    }
}

/**
 * The bar at the top of a conversation (INV-2761): what this agent has not finished, and of that
 * what waits on the person. Opened, it lists them; a task opens its detail, an inbox item opens
 * where it stands in `Needs you`. The counts are `:core`'s (`AgentWork.summary`).
 *
 * It is a pill standing on the page, not a band of it: one line of counts, a chevron that says
 * whether there is more, and rows that carry a mark, a title and a state.
 */
@Composable
internal fun AgentWorkPinBar(
    summary: AgentWork.Summary,
    expanded: Boolean,
    unfinishedWork: List<WorkItemSummary>,
    inboxItems: List<InboxDecisionItem>,
    onToggleExpanded: () -> Unit,
    onOpenWork: (String) -> Unit,
    onOpenInboxItem: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (summary.isQuiet && inboxItems.isEmpty()) return

    val underway = if (summary.underway > 0) {
        pluralStringResource(R.plurals.need_dock_pin_underway, summary.underway, summary.underway)
    } else {
        null
    }
    // An inbox item that concerns a task already counted as waiting is that task, not a second
    // thing: it is counted once, with the task.
    val waitingWorkIds = unfinishedWork.filter { it.waitsOnMe }.map { it.id }.toSet()
    val waitingTotal = summary.waiting + inboxItems.count { it.workId.isNullOrBlank() || it.workId !in waitingWorkIds }
    val waiting = if (waitingTotal > 0) {
        pluralStringResource(R.plurals.need_dock_pin_waiting, waitingTotal, waitingTotal)
    } else {
        null
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpanded)
                    .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DockBadge(
                    icon = Icons.Outlined.List,
                    contentDescription = null,
                    container = MaterialTheme.colorScheme.secondaryContainer,
                    onContainer = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    underway?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (underway != null && waiting != null) {
                        Text(
                            text = "·",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    waiting?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = stringResource(
                        if (expanded) R.string.need_dock_pin_collapse else R.string.need_dock_pin_expand,
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (expanded) {
                // Every row stays reachable: the list scrolls inside its own share of the screen,
                // and the counts above it keep the way back.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    for (work in unfinishedWork) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenWork(work.id) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.List,
                                contentDescription = stringResource(R.string.need_dock_pin_task),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = work.title,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            StatePill(
                                text = workStateLabel(state = work.state, waitsOnMe = work.waitsOnMe),
                                emphasized = work.waitsOnMe,
                            )
                        }
                    }
                    for (item in inboxItems) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenInboxItem(item.id) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Notifications,
                                contentDescription = stringResource(R.string.need_dock_pin_needs_you),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = item.summary,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The round mark a row or a dock starts with: an icon on a tonal disc. */
@Composable
private fun DockBadge(
    icon: ImageVector,
    contentDescription: String?,
    container: Color = MaterialTheme.colorScheme.primaryContainer,
    onContainer: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = onContainer,
            modifier = Modifier.size(16.dp),
        )
    }
}

/** A state as a pill: tonal when it waits on the person, quiet when it does not. */
@Composable
internal fun StatePill(text: String, emphasized: Boolean) {
    Surface(
        shape = RoundedCornerShape(percent = 50),
        color = if (emphasized) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        contentColor = if (emphasized) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/** The board's six states as this app says them; a state it was not built with is shown as sent. */
@Composable
internal fun workStateLabel(state: OpenEnum<WorkStateKind>, waitsOnMe: Boolean): String = when (state) {
    is OpenEnum.Known -> when (state.value) {
        WorkStateKind.OPEN -> stringResource(R.string.work_detail_state_open)
        WorkStateKind.DOING -> stringResource(R.string.work_detail_state_doing)
        WorkStateKind.BLOCKED -> if (waitsOnMe) {
            stringResource(R.string.work_detail_state_blocked_waiting)
        } else {
            stringResource(R.string.work_detail_state_blocked)
        }
        WorkStateKind.REVIEW -> stringResource(R.string.work_detail_state_review)
        WorkStateKind.DONE -> stringResource(R.string.work_detail_state_done)
        WorkStateKind.DROPPED -> stringResource(R.string.work_detail_state_dropped)
    }
    is OpenEnum.Other -> state.rawValue
}

/**
 * What a task waits on the person for, as this app says it. The contract's `waitKind` is an
 * extensible enum: a kind this client was not built with is shown as the server sent it.
 */
@Composable
internal fun waitKindLabel(waitKind: String?): String = when (waitKind) {
    null, "" -> stringResource(R.string.need_dock_pin_needs_you)
    "question" -> stringResource(R.string.work_detail_wait_question)
    "review" -> stringResource(R.string.work_detail_wait_review)
    "close-proposal" -> stringResource(R.string.work_detail_wait_close_proposal)
    "reauthorize" -> stringResource(R.string.work_detail_wait_reauthorize)
    "flagged" -> stringResource(R.string.work_detail_wait_flagged)
    "nudged" -> stringResource(R.string.work_detail_wait_nudged)
    "waiting" -> stringResource(R.string.work_detail_wait_waiting)
    else -> waitKind
}

/** The deadline as this phone writes a moment, in its time zone; the text as it came when it is not a moment. */
private fun formatDockDeadline(context: Context, raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    return runCatching { LocalFormats.moment(context, OffsetDateTime.parse(raw).toInstant()) }.getOrDefault(raw)
}

private const val TAG_NEED_DOCK = "NeedDockView"
