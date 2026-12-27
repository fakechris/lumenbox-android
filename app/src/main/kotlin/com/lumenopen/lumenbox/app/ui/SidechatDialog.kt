package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ConversationNotFoundException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SidechatDialog(
    source: CommittedMessage,
    draft: String,
    onDraftChanged: (String) -> Unit,
    canStart: Boolean,
    online: Boolean,
    onSend: suspend (String, String, String) -> String,
    onOpen: (String) -> Unit,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onAccessRemoved: (() -> Unit)?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val point = rememberSaveable(source.id) { source.sidePoint.orEmpty() }
    var requestId by rememberSaveable(source.id) { mutableStateOf(UUID.randomUUID().toString()) }
    var sending by remember { mutableStateOf(false) }
    var failure by rememberSaveable { mutableStateOf<String?>(null) }
    var missing by rememberSaveable { mutableStateOf(false) }
    val stale = missing || point.isBlank() || point != source.sidePoint
    AlertDialog(
        onDismissRequest = { if (!sending) onDismiss() },
        title = { Text(stringResource(R.string.sidechat_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (source.text.isNotBlank()) {
                    Text(source.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(enabled = !sending, onClick = {
                        copyTextToClipboard(context, source.text)
                        onDismiss()
                    }) { Text(stringResource(R.string.conversation_copy_message)) }
                }
                for (link in source.sidechats) {
                    TextButton(enabled = !sending, onClick = { onOpen(link.conversationId) }) {
                        Text(
                            link.title.ifBlank { stringResource(R.string.sidechat_open) },
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (canStart) {
                    Text(stringResource(R.string.sidechat_context))
                    OutlinedTextField(
                        value = draft,
                        onValueChange = {
                            if (it != draft && it.length <= 20_000) {
                                onDraftChanged(it)
                                requestId = UUID.randomUUID().toString()
                                failure = null
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !sending,
                        label = { Text(stringResource(R.string.sidechat_new)) },
                        maxLines = 5,
                    )
                    val problem = when {
                        stale -> stringResource(R.string.sidechat_missing)
                        !online -> stringResource(R.string.sidechat_offline)
                        else -> failure
                    }
                    if (problem != null) Text(problem, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            if (canStart && stale) {
                TextButton(onClick = onRefresh) { Text(stringResource(R.string.sidechat_refresh)) }
            } else if (canStart) {
                TextButton(
                    enabled = online && !sending && draft.isNotBlank(),
                    onClick = {
                        if (sending) return@TextButton
                        sending = true
                        failure = null
                        scope.launch {
                            try {
                                onOpen(onSend(point, draft, requestId))
                            } catch (err: CancellationException) {
                                throw err
                            } catch (_: ConversationNotFoundException) {
                                missing = true
                            } catch (err: Exception) {
                                if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                                    onDismiss()
                                    onAccessRemoved?.invoke()
                                } else if (err is ApiEnvelopeException) {
                                    failure = context.getString(R.string.conversation_send_failed, err.envelope.code, err.envelope.error)
                                } else {
                                    failure = context.getString(R.string.sidechat_failed)
                                }
                            } finally {
                                sending = false
                            }
                        }
                    },
                ) { Text(stringResource(if (sending) R.string.sidechat_sending else R.string.conversation_send)) }
            }
        },
        dismissButton = {
            TextButton(enabled = !sending, onClick = onDismiss) { Text(stringResource(R.string.conversation_question_cancel)) }
        },
    )
}
