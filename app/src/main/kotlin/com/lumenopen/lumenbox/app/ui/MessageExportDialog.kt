package com.lumenopen.lumenbox.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ExportAccessDenied
import com.lumenopen.lumenbox.conversation.ExportChanged
import com.lumenopen.lumenbox.conversation.ExportMessage
import com.lumenopen.lumenbox.conversation.MAX_EXPORT_MESSAGES
import com.lumenopen.lumenbox.conversation.MessageExport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MessageExportDialog(
    conversationId: String,
    messages: List<CommittedMessage>,
    preview: suspend (String, List<String>) -> MessageExport,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val choices = remember(messages, conversationId) {
        messages.filter {
            it.conversationId == conversationId && !it.pendingSend && it.id.startsWith("m_") &&
                (it.kind == "person" || it.kind == "agent") && it.text.isNotBlank()
        }.distinctBy { it.id }
    }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var masked by remember { mutableStateOf(emptySet<String>()) }
    var edits by remember { mutableStateOf(emptyMap<ExportMessage, String>()) }
    var editing by remember { mutableStateOf<ExportMessage?>(null) }
    var review by remember { mutableStateOf<MessageExport?>(null) }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var closed by remember { mutableStateOf(false) }
    fun close() {
        closed = true
        dismiss()
    }
    fun back() {
        error = null
        when {
            busy -> close()
            image != null -> image = null
            review != null -> review = null
            else -> close()
        }
    }
    val reviewed = review
    val bitmap = image
    val ids = choices.map { it.id }.filter { it in selected }
    fun advance() {
        if (busy || closed) return
        busy = true
        error = null
        scope.launch {
            try {
                when {
                    reviewed == null -> review = preview(conversationId, ids)
                    bitmap == null -> image = withContext(Dispatchers.Default) {
                        val visible = reviewed.items.map { it.copy(text = edits[it] ?: it.text) }
                        context.messageImage(visible, masked)
                    }
                    else -> {
                        reviewed.confirm()
                        if (closed) return@launch
                        val (file, chooser) = withContext(Dispatchers.IO) { context.prepareMessageShare(bitmap) }
                        if (closed) file.delete() else {
                            try {
                                // Keep the secure preview behind the translucent chooser, including on cancel.
                                context.startActivity(chooser)
                            } catch (failure: Exception) {
                                file.delete()
                                throw failure
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (bitmap != null) {
                    image = null
                    review = null
                }
                error = when (failure) {
                    is ExportAccessDenied -> R.string.message_export_access
                    is ExportChanged -> R.string.message_export_changed
                    is ImageTooLong -> R.string.message_export_large
                    else -> R.string.message_export_failed
                }
            } finally {
                busy = false
            }
        }
    }

    editing?.let { item ->
        MaskSelection(edits[item] ?: item.text, onDismiss = { editing = null }) { result ->
            edits = edits + (item to result)
            editing = null
        }
    }

    Dialog(onDismissRequest = ::back, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false, securePolicy = SecureFlagPolicy.SecureOn,
    )) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val heading = when {
                    bitmap != null -> stringResource(R.string.message_export_preview)
                    reviewed != null -> stringResource(R.string.message_export_hint)
                    else -> stringResource(R.string.message_export_select, ids.size, MAX_EXPORT_MESSAGES)
                }
                Text(heading, style = MaterialTheme.typography.titleMedium)
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(onClick = ::back) {
                        Text(stringResource(if (busy || reviewed == null) R.string.conversation_question_cancel else R.string.conversation_back))
                    }
                    Button(onClick = ::advance, enabled = !busy && (reviewed != null || ids.isNotEmpty())) {
                        Text(stringResource(when {
                            bitmap != null -> R.string.message_export_share
                            reviewed != null -> R.string.message_export_preview
                            else -> R.string.message_export_review
                        }))
                    }
                }
                key(reviewed, bitmap) {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                        when {
                            bitmap != null -> {
                                // Keep individual textures below the device limit, even for a very tall image.
                                items((bitmap.height + 2047) / 2048) { index ->
                                    val tile = remember(bitmap, index) {
                                        val y = index * 2048
                                        Bitmap.createBitmap(bitmap, 0, y, bitmap.width, minOf(2048, bitmap.height - y))
                                    }
                                    Image(tile.asImageBitmap(), null, Modifier.fillMaxWidth().aspectRatio(tile.width.toFloat() / tile.height))
                                }
                            }
                            reviewed != null -> items(reviewed.items, key = { it.id }) { item ->
                                val hidden = item.id in masked
                                ExportRow(item.kind, if (hidden) stringResource(R.string.message_export_hidden) else edits[item] ?: item.text, hidden, enabled = !busy) {
                                    masked = if (hidden) masked - item.id else masked + item.id
                                }
                                if (!hidden) {
                                    Row {
                                        TextButton(enabled = !busy, onClick = { editing = item }) {
                                            Text(stringResource(R.string.message_export_partial))
                                        }
                                        if (item in edits) {
                                            TextButton(enabled = !busy, onClick = { edits = edits - item }) {
                                                Text(stringResource(R.string.message_export_restore))
                                            }
                                        }
                                    }
                                }
                            }
                            choices.isEmpty() -> item { Text(stringResource(R.string.message_export_empty)) }
                            else -> items(choices, key = { it.id }) { item ->
                                val checked = item.id in selected
                                ExportRow(item.kind, item.text, checked, !busy && (checked || ids.size < MAX_EXPORT_MESSAGES), 5) {
                                    selected = if (checked) selected - item.id else selected + item.id
                                }
                            }
                        }
                    }
                }
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun ExportRow(
    kind: String?,
    text: String,
    checked: Boolean,
    enabled: Boolean = true,
    lines: Int = Int.MAX_VALUE,
    toggle: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled, Role.Checkbox) { toggle() }.padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(checked, null, enabled = enabled)
        Column {
            Text(stringResource(if (kind == "person") R.string.conversation_role_user else R.string.conversation_role_agent),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(text, maxLines = lines, overflow = TextOverflow.Ellipsis)
        }
    }
}

internal fun maskRange(text: String, range: TextRange): String {
    require(!range.collapsed)
    return text.replaceRange(range.min, range.max, "•••")
}

@Composable
private fun MaskSelection(text: String, onDismiss: () -> Unit, onApply: (String) -> Unit) {
    var field by remember(text) { mutableStateOf(TextFieldValue(text)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.message_export_partial)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.message_export_range_hint))
                OutlinedTextField(
                    value = field,
                    onValueChange = { field = field.copy(selection = it.selection) },
                    readOnly = true,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !field.selection.collapsed, onClick = { onApply(maskRange(text, field.selection)) }) {
                Text(stringResource(R.string.message_export_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.conversation_question_cancel)) }
        },
    )
}
