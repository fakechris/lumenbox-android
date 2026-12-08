package com.lumenopen.lumenbox.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApprovalGrantScope
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.inbox.InboxRefusedException
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.ToolApprovalDecision
import com.lumenopen.lumenbox.inbox.WorkResolutionKind
import com.lumenopen.lumenbox.app.security.DeviceAuthCapabilityProbe
import com.lumenopen.lumenbox.app.words.text
import com.lumenopen.lumenbox.security.StepUpAuthenticationException
import com.lumenopen.lumenbox.security.StepUpCancelledException
import com.lumenopen.lumenbox.security.StepUpScreenLockRequiredException
import android.util.Log
import kotlinx.coroutines.launch

/**
 * Polymorphic `Needs you` Compose inbox section (`docs/106 §4.2`, `docs/110 §1, §4.4`, INV-2256).
 *
 * - Tool approvals expose ONLY `once` and `session` (never `"always"`), invoking hardware
 *   `BiometricPrompt` when `stepUpRequired == true`.
 * - `SecretPrompt` (`AskSecret`) opens a `FLAG_SECURE` screenshot/screen-recording-protected
 *   write-only dialog that submits straight into the server vault without local caching.
 * - Unknown decision kinds (`Other`) render `summary` gracefully and guide the user to desktop/web.
 */
@Composable
fun NeedsYouInboxSection(
    items: List<InboxDecisionItem>,
    isOnline: Boolean,
    pendingOfflineActions: Int = 0,
    coordinator: NeedsYouInboxCoordinator,
    highlightedInboxId: String? = null,
    onClearHighlightedInboxId: (() -> Unit)? = null,
    onItemsChanged: (List<InboxDecisionItem>) -> Unit,
    onAccessRemoved: (() -> Unit)? = null,
    // INV-2760: this inbox was read again from the installation — the box over every installation
    // reads the others with it. Only a read calls it; answering a card does not.
    onRefreshed: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val stepUpCancelledFeedback = stringResource(R.string.inbox_step_up_cancelled)
    val actionFailedFeedback = stringResource(R.string.inbox_action_failed)
    val syncFailedFeedback = stringResource(R.string.inbox_problem_sync_failed)
    var activeSecretPrompt by remember { mutableStateOf<InboxDecisionItem.SecretPrompt?>(null) }
    var actionFeedback by remember { mutableStateOf<String?>(null) }
    var approvalConfirmed by remember { mutableStateOf(false) }
    var showEnrollScreenLockCta by remember { mutableStateOf(false) }
    var busyItemId by remember { mutableStateOf<String?>(null) }

    fun executeDecision(itemId: String, block: suspend () -> Unit) {
        busyItemId = itemId
        actionFeedback = null
        approvalConfirmed = false
        showEnrollScreenLockCta = false
        scope.launch {
            try {
                block()
                onItemsChanged(coordinator.readCachedItems())
            } catch (_: StepUpCancelledException) {
                actionFeedback = stepUpCancelledFeedback
            } catch (err: StepUpScreenLockRequiredException) {
                actionFeedback = err.problem.text(context)
                showEnrollScreenLockCta = true
            } catch (err: InboxRefusedException) {
                actionFeedback = err.reason.text(context)
            } catch (err: StepUpAuthenticationException) {
                actionFeedback = err.problem.text(context)
            } catch (err: ApiEnvelopeException) {
                if (err.envelope.isAccessRemoved) {
                    onAccessRemoved?.invoke()
                } else {
                    actionFeedback = context.getString(R.string.inbox_submit_failed, err.envelope.code, err.envelope.error)
                }
            } catch (err: Throwable) {
                Log.w(TAG_INBOX_SECTION, "inbox decision failed: " + failureName(err))
                actionFeedback = actionFailedFeedback
            } finally {
                busyItemId = null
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
                            scope.launch {
                                runCatching {
                                    coordinator.flushPendingDecisions()
                                    onItemsChanged(coordinator.refreshInbox())
                                    onRefreshed()
                                }.onFailure { err ->
                                    if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                                        onAccessRemoved?.invoke()
                                    } else {
                                        Log.w(TAG_INBOX_SECTION, "syncing the inbox failed: " + failureName(err))
                                        actionFeedback = syncFailedFeedback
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

            actionFeedback?.let { msg ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = msg,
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
                                Text(stringResource(R.string.inbox_enroll_screen_lock))
                            }
                        }
                    }
                }
            }

            if (approvalConfirmed) {
                Text(
                    stringResource(R.string.inbox_approval_confirmed),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            if (items.isEmpty()) {
                Text(stringResource(R.string.inbox_empty), style = MaterialTheme.typography.bodyMedium)
            } else {
                val orderedItems = if (!highlightedInboxId.isNullOrBlank()) {
                    val focused = items.filter { it.id == highlightedInboxId }
                    val rest = items.filterNot { it.id == highlightedInboxId }
                    focused + rest
                } else {
                    items
                }
                for (item in orderedItems) {
                    HorizontalDivider()
                    if (item.id == highlightedInboxId) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AssistChip(
                                onClick = { onClearHighlightedInboxId?.invoke() },
                                label = { Text(stringResource(R.string.inbox_deeplink_chip, item.id)) },
                            )
                        }
                    }
                    val isItemBusy = busyItemId == item.id
                    when (item) {
                        is InboxDecisionItem.ToolApproval -> ToolApprovalCard(
                            item = item,
                            busy = isItemBusy,
                            onDecision = { decision ->
                                executeDecision(item.id) {
                                    val delivered = coordinator.submitToolApproval(item, decision)
                                    approvalConfirmed = delivered && decision is ToolApprovalDecision.Allow
                                }
                            },
                        )

                        is InboxDecisionItem.SecretPrompt -> SecretPromptCard(
                            item = item,
                            busy = isItemBusy,
                            isOnline = isOnline,
                            onOpenSecureSheet = { activeSecretPrompt = item },
                        )

                        is InboxDecisionItem.OutboxDraft -> OutboxDraftCard(
                            item = item,
                            busy = isItemBusy,
                            onApprove = { approve ->
                                executeDecision(item.id) {
                                    val delivered = coordinator.decideOutboxDraft(item, approve)
                                    approvalConfirmed = delivered && approve
                                }
                            },
                        )

                        is InboxDecisionItem.Question -> QuestionCard(
                            item = item,
                            busy = isItemBusy,
                            onSubmitAnswer = { answer ->
                                executeDecision(item.id) {
                                    coordinator.answerQuestion(item, answer)
                                }
                            },
                        )

                        is InboxDecisionItem.CloseProposal -> CloseProposalCard(
                            item = item,
                            busy = isItemBusy,
                            onResolve = { kind ->
                                executeDecision(item.id) {
                                    coordinator.resolveWorkItem(item.id, item.workId.orEmpty(), kind)
                                }
                            },
                        )

                        is InboxDecisionItem.ExceptionRecovery -> ExceptionRecoveryCard(
                            item = item,
                            busy = isItemBusy,
                            onResolve = { kind ->
                                executeDecision(item.id) {
                                    coordinator.resolveWorkItem(item.id, item.workId.orEmpty(), kind)
                                }
                            },
                        )

                        is InboxDecisionItem.Other -> UnknownOtherCard(item = item)
                    }
                }
            }
        }
    }

    activeSecretPrompt?.let { prompt ->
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ToolApprovalCard(
    item: InboxDecisionItem.ToolApproval,
    busy: Boolean,
    onDecision: (ToolApprovalDecision) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.inbox_tool_approval_title, item.toolName), style = MaterialTheme.typography.titleSmall)
            if (item.stepUpRequired) {
                AssistChip(
                    onClick = {},
                    enabled = false,
                    label = { Text(stringResource(R.string.inbox_step_up_chip)) },
                )
            }
        }
        // `approval.description`: the action exactly as it will run — what consent is given to.
        Text(item.description, style = MaterialTheme.typography.bodyMedium)
        item.why?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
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
                OutlinedButton(
                    onClick = { onDecision(ToolApprovalDecision.Allow(ApprovalGrantScope.SESSION)) },
                    enabled = !busy,
                ) {
                    Text(stringResource(R.string.inbox_allow_session))
                }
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
    onApprove: (Boolean) -> Unit,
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
                Button(onClick = { onApprove(true) }, enabled = !busy) {
                    Text(if (item.stepUpRequired) stringResource(R.string.inbox_confirm_sending_step_up) else stringResource(R.string.inbox_confirm_sending))
                }
            }
            if (item.may("reject")) {
                OutlinedButton(onClick = { onApprove(false) }, enabled = !busy) {
                    Text(stringResource(R.string.inbox_refuse_sending))
                }
            }
        }
    }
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

@Composable
internal fun UnknownOtherCard(item: InboxDecisionItem.Other) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.inbox_unknown_title, item.rawKind), style = MaterialTheme.typography.titleSmall)
            Text(item.summary, style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(R.string.inbox_unknown_hint),
                style = MaterialTheme.typography.bodySmall,
            )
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
