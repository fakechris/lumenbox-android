package com.lumenopen.lumenbox.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.InboxDecisionItem.ToolApproval
import com.lumenopen.lumenbox.inbox.ApprovalNotice
import com.lumenopen.lumenbox.inbox.ApprovalStatus

@Composable
internal fun ApprovalContext(item: ToolApproval, installationName: String?) {
    val source = listOfNotNull(installationName, item.agentName ?: item.agentId).filter { it.isNotBlank() }
    if (source.isNotEmpty()) {
        Text(stringResource(R.string.approval_source, source.joinToString(" · ")), style = MaterialTheme.typography.labelMedium)
    }
    item.why?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    item.wire.ifIgnored?.takeIf { it.isNotBlank() }?.let {
        Text(stringResource(R.string.approval_ignored, it), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun ApprovalFeedback(notice: ApprovalNotice) {
    val status = when (notice.status) {
        ApprovalStatus.SUBMITTING -> R.string.approval_submitting
        ApprovalStatus.WAITING -> R.string.approval_waiting
        ApprovalStatus.UNKNOWN -> R.string.approval_unknown
        ApprovalStatus.ALLOWED -> R.string.parity_status_allowed
        ApprovalStatus.DENIED -> R.string.parity_status_denied
        ApprovalStatus.EXPIRED -> R.string.parity_status_expired
        ApprovalStatus.WITHDRAWN -> R.string.parity_status_withdrawn
    }
    Text(
        listOfNotNull(
            stringResource(R.string.approval_notice, notice.subject, stringResource(status)),
            notice.handledBy?.let { stringResource(R.string.approval_handler, it) },
        ).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

class ApprovalRecovery(val label: Int, val open: () -> Unit)

@Composable
internal fun ApprovalRecoveryButton(recovery: ApprovalRecovery?) {
    if (recovery != null) {
        TextButton(onClick = recovery.open) { Text(stringResource(recovery.label)) }
    }
}
