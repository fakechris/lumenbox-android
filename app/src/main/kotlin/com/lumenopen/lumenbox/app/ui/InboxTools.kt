package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.InboxDecisionItem.ToolApproval
import com.lumenopen.lumenbox.generated.models.InboxAllowOutcome
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.WorkspaceActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class InboxFilter(val label: Int) {
    ALL(R.string.parity_all),
    APPROVALS(R.string.parity_approvals),
    VERIFY(R.string.parity_verify),
    URGENT(R.string.parity_urgent);

    fun matches(item: InboxDecisionItem) = when (this) {
        ALL -> true
        APPROVALS -> item is ToolApproval
        VERIFY -> item.stepUpRequired
        URGENT -> item.wire.urgent == true
    }
}

@Composable
internal fun InboxTools(
    coordinator: NeedsYouInboxCoordinator,
    items: List<InboxDecisionItem>,
    online: Boolean,
    filter: InboxFilter,
    select: (InboxFilter) -> Unit,
    onAccessRemoved: (() -> Unit)?,
    onChanged: (List<InboxDecisionItem>) -> Unit,
) {
    var receipts by remember(coordinator) { mutableStateOf(false) }
    var batch by remember(coordinator) { mutableStateOf<List<ToolApproval>?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        InboxFilter.entries.forEach {
            FilterChip(selected = it == filter, onClick = { select(it) }, label = { Text(stringResource(it.label)) })
        }
    }
    Row {
        TextButton(enabled = online, onClick = { receipts = true }) { Text(stringResource(R.string.parity_receipts)) }
        val eligible = remember(items) { items.filterIsInstance<ToolApproval>().filter(WorkspaceActions::eligible) }
        if (eligible.isNotEmpty()) {
            TextButton(enabled = online, onClick = { batch = eligible }) { Text(stringResource(R.string.parity_batch)) }
        }
    }
    if (receipts) ReceiptDialog(coordinator.workspace, onAccessRemoved) { receipts = false }
    batch?.let { candidates ->
        BatchDialog(candidates, coordinator, online && items.containsAll(candidates), onAccessRemoved, onChanged) { batch = null }
    }
}

@Composable
private fun BatchDialog(
    candidates: List<ToolApproval>,
    coordinator: NeedsYouInboxCoordinator,
    online: Boolean,
    onAccessRemoved: (() -> Unit)?,
    onChanged: (List<InboxDecisionItem>) -> Unit,
    close: () -> Unit,
) {
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var outcomes by remember { mutableStateOf<List<InboxAllowOutcome>?>(null) }
    var visible by remember { mutableIntStateOf(50) }
    WorkspaceDialog(stringResource(R.string.parity_batch), close) {
        val result = outcomes
        if (result == null) {
            Text(stringResource(R.string.parity_batch_hint))
            candidates.take(visible).forEach { item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val checked = item.id in selected
                    Checkbox(
                        checked = checked,
                        enabled = checked || selected.size < WorkspaceActions.BATCH_LIMIT,
                        onCheckedChange = { selected = if (it) selected + item.id else selected - item.id },
                    )
                    Text(listOfNotNull(item.agentName, item.description).joinToString(" · "))
                }
            }
            if (visible < candidates.size) {
                TextButton(onClick = { visible += 50 }) { Text(stringResource(R.string.parity_more)) }
            }
            if (online && selected.isNotEmpty()) {
                val chosen = candidates.filter { it.id in selected }
                ConfirmAction(
                    pluralStringResource(R.plurals.parity_allow_count, chosen.size, chosen.size),
                    chosen.joinToString("\n") { listOfNotNull(it.agentName, it.description).joinToString(" · ") },
                    onAccessRemoved,
                ) {
                    val results = withContext(Dispatchers.IO) { coordinator.allowOnce(chosen).results }
                    onChanged(withContext(Dispatchers.IO) { coordinator.readCachedItems() })
                    outcomes = results
                }
            }
        } else {
            result.forEach { row ->
                val item = candidates.first { it.id == row.id }
                Text(item.description + " · " + workspaceLabel(row.outcome))
                if (row.outcome != "allowed") Text(stringResource(R.string.parity_refused_hint))
            }
        }
    }
}

@Composable
private fun ReceiptDialog(api: WorkspaceActions, onAccessRemoved: (() -> Unit)?, close: () -> Unit) {
    var since by remember { mutableLongStateOf(0L) }
    WorkspaceDialog(stringResource(R.string.parity_receipts), close) {
        LiveRead(since, onAccessRemoved, { api.receipts(since) }) { page ->
            if (page.reset) Text(stringResource(R.string.parity_history_reset))
            if (page.items.isEmpty()) Text(stringResource(R.string.parity_empty))
            page.items.forEach {
                HorizontalDivider()
                Text(listOfNotNull(it.title, it.agentName, workspaceLabel(it.outcome)).joinToString(" · "))
                Text(listOfNotNull(it.by.name, workspaceMoment(it.at.toString())).joinToString(" · "))
                listOfNotNull(it.text, it.approval?.detail, it.approval?.reason).forEach { detail -> Text(detail) }
            }
            if (page.hasMore && page.durableSeq > since) {
                TextButton(onClick = { since = page.durableSeq }) { Text(stringResource(R.string.parity_newer)) }
            }
        }
    }
}

@Composable
internal fun BoxStatus(api: WorkspaceActions, online: Boolean, onAccessRemoved: (() -> Unit)?) {
    var open by remember(api) { mutableStateOf(false) }
    TextButton(onClick = { open = true }, enabled = online) { Text(stringResource(R.string.parity_boxes)) }
    if (open) WorkspaceDialog(stringResource(R.string.parity_boxes), { open = false }) {
        LiveRead(api, onAccessRemoved, { api.boxes() }) { page ->
            if (page.items.isEmpty()) Text(stringResource(R.string.parity_no_boxes))
            page.items.forEach { box ->
                Text(box.name + " · " + workspaceLabel(box.state))
                box.needsYou?.let { Text(pluralStringResource(R.plurals.parity_pending, it, it)) }
                box.handedFrom?.let {
                    Text(stringResource(R.string.parity_from, it.name))
                    when (it.signIns) {
                        "cleared" -> Text(stringResource(R.string.parity_cleared))
                        "clearing" -> Text(stringResource(R.string.parity_clearing))
                        else -> Text(stringResource(R.string.parity_uncleared), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ServerPushCheck(api: WorkspaceActions, onAccessRemoved: (() -> Unit)?) {
    var revision by remember(api) { mutableIntStateOf(0) }
    var result by remember(api) { mutableStateOf<String?>(null) }
    Text(stringResource(R.string.parity_push), style = MaterialTheme.typography.titleMedium)
    LiveRead(revision, onAccessRemoved, { api.diagnostics() }) { info ->
        Text(stringResource(when {
            !info.pushOn -> R.string.parity_push_off
            !info.registered -> R.string.parity_push_unregistered
            info.quietNow == true -> R.string.parity_push_quiet
            else -> R.string.parity_push_on
        }))
        ConfirmAction(stringResource(R.string.parity_push_test), stringResource(R.string.parity_push_test_hint), onAccessRemoved) {
            result = api.testPush().reason
            revision++
        }
        info.items.forEach { Text(workspaceMoment(it.at.toString()) + " · " + it.reason) }
    }
    result?.let { Text(stringResource(R.string.parity_push_result, it)) }
}
