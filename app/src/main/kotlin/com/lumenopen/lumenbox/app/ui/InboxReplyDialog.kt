package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.generated.models.InboxReply
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.ReplyRecoveryAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID

internal data class ReplyAttempt(
    val action: ReplyRecoveryAction,
    val recoveryToken: String,
    val key: String = UUID.randomUUID().toString(),
)

@Composable
internal fun InboxReplyDialog(
    item: InboxDecisionItem,
    coordinator: NeedsYouInboxCoordinator,
    isOnline: Boolean,
    pending: ReplyAttempt?,
    onAttemptChanged: (ReplyAttempt?) -> Unit,
    onDismiss: () -> Unit,
    onItemsChanged: (List<InboxDecisionItem>) -> Unit,
    onAccessRemoved: (() -> Unit)?,
    onRecovered: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var reply by remember { mutableStateOf<InboxReply?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<Int?>(null) }
    var unavailable by remember { mutableStateOf(false) }

    fun failed(failure: Exception, submitting: Boolean) {
        if (failure is CancellationException) throw failure
        val envelope = failure as? ApiEnvelopeException
        when {
            envelope?.envelope?.isAccessRemoved == true -> {
                onAttemptChanged(null)
                onDismiss()
                onAccessRemoved?.invoke()
            }
            envelope?.statusCode in listOf(401, 403, 404) -> {
                reply = null
                onAttemptChanged(null)
                unavailable = true
                error = R.string.inbox_reply_unavailable
            }
            envelope?.envelope?.code == "reply-recovery-refused" -> {
                reply = null
                onAttemptChanged(null)
                error = R.string.inbox_reply_changed
            }
            !submitting && failure is IOException -> error = R.string.inbox_reply_offline
            else -> error = if (submitting) R.string.inbox_reply_attempt_failed else R.string.inbox_reply_load_failed
        }
        coordinator.readCachedItemsOrNull()?.let(onItemsChanged)
    }

    LaunchedEffect(reload, isOnline) {
        if (!isOnline || reply != null || unavailable) return@LaunchedEffect
        busy = true
        try {
            reply = coordinator.readUndeliveredReply(item)
            error = null
        } catch (failure: Exception) {
            failed(failure, submitting = false)
        } finally {
            busy = false
        }
    }

    fun submit(action: ReplyRecoveryAction) {
        if (!isOnline || busy) return
        val attempt = pending ?: ReplyAttempt(action, reply?.recoveryToken ?: return)
        onAttemptChanged(attempt)
        busy = true
        error = null
        scope.launch {
            try {
                val ack = coordinator.recoverUndeliveredReply(item, attempt.action, attempt.recoveryToken, attempt.key)
                onAttemptChanged(null)
                coordinator.readCachedItemsOrNull()?.let(onItemsChanged)
                if (ack.outcome in listOf("sent", "discarded")) {
                    onRecovered(ack.outcome)
                } else {
                    reply = null
                    error = R.string.inbox_reply_unconfirmed
                }
            } catch (failure: Exception) {
                failed(failure, submitting = true)
            } finally {
                busy = false
            }
        }
    }

    val preview = reply
    val mayResend = preview?.canResend == true && item.may(ReplyRecoveryAction.RESEND.offer)
    val mayDiscard = preview?.canDiscard == true && item.may(ReplyRecoveryAction.DISCARD.offer)
    val attempt = pending
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.inbox_reply_title)) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!isOnline && error != R.string.inbox_reply_offline) Text(stringResource(R.string.inbox_reply_offline))
                if (busy) Text(stringResource(if (attempt == null) R.string.inbox_reply_loading else R.string.inbox_reply_working))
                val message = error ?: R.string.inbox_reply_attempt_failed.takeIf { attempt != null && !busy }
                message?.let { Text(stringResource(it)) }
                if (preview != null) {
                    Text(stringResource(R.string.inbox_reply_destination, preview.destination))
                    if (preview.fate != "not-sent") Text(stringResource(R.string.inbox_reply_unknown))
                    Text(preview.content.ifBlank { stringResource(R.string.inbox_reply_no_content) })
                }
            }
        },
        confirmButton = {
            when {
                attempt != null -> TextButton(onClick = { submit(attempt.action) }, enabled = isOnline && !busy) {
                    Text(stringResource(R.string.inbox_reply_retry_action))
                }
                mayResend -> TextButton(onClick = { submit(ReplyRecoveryAction.RESEND) }, enabled = isOnline && !busy) {
                    Text(stringResource(R.string.inbox_reply_resend))
                }
                !unavailable && (error != null || (preview != null && !mayDiscard)) -> TextButton(
                    onClick = { reply = null; reload++ },
                    enabled = isOnline && !busy,
                ) {
                    Text(stringResource(R.string.inbox_reply_reload))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.inbox_reply_close)) }
            if (attempt == null && mayDiscard) {
                TextButton(onClick = { submit(ReplyRecoveryAction.DISCARD) }, enabled = isOnline && !busy) {
                    Text(stringResource(R.string.inbox_reply_discard))
                }
            }
        },
    )
}
