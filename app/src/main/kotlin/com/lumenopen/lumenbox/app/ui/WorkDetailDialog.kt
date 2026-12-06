package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.conversation.WorkItemSummary

/**
 * A task's detail, as far as this piece goes (INV-2761): what the conversation's pin bar, a task
 * named in the words, and a deliverable's card open. It shows what the contract's `Work` carries —
 * title, state, agent, what it waits on the person for, the request and the latest progress, and
 * its deliverables. Decisions, history and the sub-task tree are INV-2762's; this dialog is the
 * place they land in.
 */
@Composable
internal fun WorkDetailDialog(
    work: WorkItemSummary?,
    loading: Boolean,
    errorMessage: String?,
    busyDeliverableId: String?,
    isOnline: Boolean,
    onPreviewDeliverable: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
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
                        Text(work.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = workStateLabel(state = work.state, waitsOnMe = work.waitsOnMe),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (work.waitsOnMe) {
                            Text(
                                text = stringResource(
                                    R.string.work_detail_waits_on_me,
                                    work.waitKind ?: stringResource(R.string.need_dock_pin_needs_you),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        (work.agentName ?: work.agentId)?.takeIf { it.isNotBlank() }?.let { agent ->
                            Text(
                                text = stringResource(R.string.work_detail_agent, agent),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        work.description?.takeIf { it.isNotBlank() }?.let { request ->
                            HorizontalDivider()
                            Text(stringResource(R.string.work_detail_request), style = MaterialTheme.typography.labelLarge)
                            Text(request, style = MaterialTheme.typography.bodyMedium)
                        }
                        work.summary?.takeIf { it.isNotBlank() }?.let { progress ->
                            HorizontalDivider()
                            Text(stringResource(R.string.work_detail_progress), style = MaterialTheme.typography.labelLarge)
                            Text(progress, style = MaterialTheme.typography.bodyMedium)
                        }
                        val deliverableRows = work.deliverables.map { it.id to it.title } +
                            work.deliverableIds.filterNot { id -> work.deliverables.any { it.id == id } }.map { it to it }
                        if (deliverableRows.isNotEmpty()) {
                            HorizontalDivider()
                            Text(stringResource(R.string.work_detail_deliverables), style = MaterialTheme.typography.labelLarge)
                            for ((id, title) in deliverableRows) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                    OutlinedButton(
                                        onClick = { onPreviewDeliverable(id) },
                                        enabled = isOnline && busyDeliverableId != id,
                                    ) {
                                        Text(stringResource(R.string.conversation_deliverable_card_preview))
                                    }
                                }
                            }
                        }
                        work.conversationId?.takeIf { it.isNotBlank() }?.let { conversationId ->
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
}
