package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.MessageRole
import com.lumenopen.lumenbox.conversation.VirtualizedChatTimelineItem
import com.lumenopen.lumenbox.conversation.VirtualizedChatTimelineItem.CommittedTurnItem

private fun loadedQuestions(timeline: List<VirtualizedChatTimelineItem>) =
    timeline.filterIsInstance<CommittedTurnItem>().filter {
        (it.message.role as? OpenEnum.Known)?.value == MessageRole.USER
    }

@Composable
private fun questionText(message: CommittedMessage): String =
    message.text.ifBlank {
        message.attachments.joinToString { it.name }.ifBlank {
            stringResource(R.string.conversation_question_attachment)
        }
    }

@Composable
internal fun QuestionDirectory(
    timeline: List<VirtualizedChatTimelineItem>,
    onDismiss: () -> Unit,
    onJump: (String) -> Unit,
) {
    val questions = remember(timeline) { loadedQuestions(timeline) }
    val directoryState = rememberLazyListState()
    var previewKey by remember { mutableStateOf<String?>(null) }
    val previewIndex = questions.indexOfFirst { it.stableKey == previewKey }
    val preview = questions.getOrNull(previewIndex)

    @Composable
    fun label(index: Int, message: CommittedMessage) = stringResource(
        R.string.conversation_question_number,
        index + 1,
        LocalFormats.conversationMoment(LocalContext.current, message.createdAt) ?: message.createdAt,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            if (preview == null) {
                Text(stringResource(R.string.conversation_questions))
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { previewKey = null }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.conversation_question_back))
                    }
                    Text(label(previewIndex, preview.message), style = MaterialTheme.typography.titleMedium)
                }
            }
        },
        text = {
            if (preview != null) {
                Text(questionText(preview.message), Modifier.verticalScroll(rememberScrollState()))
            } else if (questions.isEmpty()) {
                Text(stringResource(R.string.conversation_question_empty))
            } else {
                Column {
                    Text(stringResource(R.string.conversation_question_scope))
                    LazyColumn(state = directoryState) {
                        itemsIndexed(questions, key = { _, item -> item.stableKey }) { index, item ->
                            Column(
                                Modifier.fillMaxWidth().clickable { previewKey = item.stableKey }
                                    .padding(vertical = 12.dp),
                            ) {
                                Text(
                                    label(index, item.message),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(questionText(item.message), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.conversation_question_cancel)) }
        },
        confirmButton = {
            if (preview != null) {
                TextButton(onClick = { onJump(preview.stableKey) }) {
                    Text(stringResource(R.string.conversation_question_jump))
                }
            }
        },
    )
}
