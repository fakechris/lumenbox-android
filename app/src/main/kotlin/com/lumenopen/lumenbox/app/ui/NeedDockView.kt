package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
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
import com.lumenopen.lumenbox.inbox.NeedDockLayout
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.ToolApprovalDecision
import com.lumenopen.lumenbox.inbox.WorkResolutionKind
import com.lumenopen.lumenbox.security.StepUpCancelledException
import com.lumenopen.lumenbox.security.StepUpScreenLockRequiredException
import kotlinx.coroutines.launch
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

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
    onOutboxDecision: (Boolean) -> Unit,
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
        is InboxDecisionItem.OutboxDraft -> OutboxDraftCard(item = item, busy = busy, onApprove = onOutboxDecision)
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
        is InboxDecisionItem.Other -> UnknownOtherCard(item = item)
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

    // The opened dock stands inside its share of what is left once the keyboard has its room.
    val density = LocalDensity.current
    val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp() }
    val openAtMost = NeedDockLayout.openAtMost(
        (LocalConfiguration.current.screenHeightDp - imeBottomDp.value.toInt()).coerceAtLeast(0)
    ).dp

    val cancelledText = stringResource(R.string.need_dock_step_up_cancelled)
    val failedText = stringResource(R.string.need_dock_action_failed)

    fun execute(itemId: String, block: suspend () -> Unit) {
        busyItemId = itemId
        feedback = null
        showEnrollScreenLockCta = false
        scope.launch {
            try {
                block()
                onItemsChanged(coordinator.readCachedItems())
            } catch (_: StepUpCancelledException) {
                feedback = cancelledText
            } catch (err: StepUpScreenLockRequiredException) {
                feedback = err.message
                showEnrollScreenLockCta = true
            } catch (err: ApiEnvelopeException) {
                if (err.envelope.isAccessRemoved) {
                    onAccessRemoved?.invoke()
                } else {
                    feedback = context.getString(
                        R.string.need_dock_submit_failed,
                        err.envelope.code,
                        err.envelope.error,
                    )
                }
            } catch (err: Throwable) {
                feedback = err.message ?: failedText
            } finally {
                busyItemId = null
            }
        }
    }

    val busy = busyItemId == item.id
    val factText = when {
        item.stepUpRequired -> stringResource(R.string.need_dock_fact_identity)
        !item.deadline.isNullOrBlank() -> stringResource(R.string.need_dock_fact_deadline, formatDockDeadline(item.deadline))
        item.detail.isNotBlank() -> item.detail
        else -> null
    }

    Surface(tonalElevation = 3.dp, modifier = modifier.fillMaxWidth().testTag("need-dock")) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when (layout.dock) {
                NeedDockLayout.Height.LINE -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                onOpenedChange(true)
                                onRequestKeyboardDown()
                            },
                    )
                    TextButton(onClick = { onSeeInNeedsYou(item.id) }) {
                        Text(stringResource(R.string.need_dock_see_in_needs_you))
                    }
                }

                NeedDockLayout.Height.FOLDED -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = item.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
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

                NeedDockLayout.Height.OPEN -> Column(
                    // The whole opened dock — card, feedback and the two buttons — stands inside
                    // the share; the card takes what the rest leaves it and scrolls in that.
                    modifier = Modifier.heightIn(max = openAtMost),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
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
                            onOutboxDecision = { approve ->
                                (item as? InboxDecisionItem.OutboxDraft)?.let { draft ->
                                    execute(item.id) { coordinator.decideOutboxDraft(draft, approve) }
                                }
                            },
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = { onOpenedChange(false) },
                            modifier = Modifier.testTag("need-dock-collapse"),
                        ) {
                            Text(stringResource(R.string.need_dock_collapse))
                        }
                        TextButton(onClick = { onSeeInNeedsYou(item.id) }) {
                            Text(stringResource(R.string.need_dock_see_in_needs_you))
                        }
                    }
                }

                NeedDockLayout.Height.NONE -> Unit
            }
        }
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

    Surface(tonalElevation = 1.dp, modifier = modifier.fillMaxWidth()) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpanded)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = listOfNotNull(underway, waiting).joinToString(" · "),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = stringResource(
                        if (expanded) R.string.need_dock_pin_collapse else R.string.need_dock_pin_expand,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (expanded) {
                // Every row stays reachable: the list scrolls inside its own share of the screen,
                // and the header above it keeps the way back.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    for (work in unfinishedWork) {
                        HorizontalDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenWork(work.id) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.need_dock_pin_task),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = work.title,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = workStateLabel(state = work.state, waitsOnMe = work.waitsOnMe),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    for (item in inboxItems) {
                        HorizontalDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenInboxItem(item.id) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.need_dock_pin_needs_you),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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

private fun formatDockDeadline(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    return runCatching {
        OffsetDateTime.parse(raw)
            .atZoneSameInstant(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
    }.getOrDefault(raw)
}
