package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.contract.InboxDecisionItem.ToolApproval
import com.lumenopen.lumenbox.storage.ConnectionOfflineStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ApprovalStatus { SUBMITTING, WAITING, UNKNOWN, ALLOWED, DENIED, EXPIRED, WITHDRAWN }

data class ApprovalNotice(
    val id: String,
    val conversationId: String?,
    val agentId: String?,
    val status: ApprovalStatus,
    val subject: String,
    val createdAgent: String?,
    val handledBy: String? = null,
)

/** One coordinator per installation session. Display details stay in memory only, never in the durable results. */
class ApprovalState internal constructor() {
    private val current = MutableStateFlow<Map<String, ApprovalNotice>>(emptyMap())
    val notices = current.asStateFlow()

    internal fun start(items: List<ToolApproval>): Boolean {
        while (true) {
            val before = current.value
            if (items.any { it.id in before }) return false
            val additions = items.associate { it.id to it.notice(ApprovalStatus.SUBMITTING) }
            if (current.compareAndSet(before, before + additions)) return true
        }
    }

    internal fun finish(ids: Set<String>) {
        current.update { old -> old.filterNot { it.key in ids && it.value.status == ApprovalStatus.SUBMITTING } }
    }

    internal fun publish(item: ToolApproval, status: ApprovalStatus) {
        current.update { old ->
            val notice = item.notice(status).copy(handledBy = old[item.id]?.handledBy)
            old - item.id + (item.id to notice)
        }
    }

    internal fun settle(id: String, status: ApprovalStatus, handledBy: String? = null) {
        current.update { old ->
            val notice = old[id] ?: return@update old
            old - id + (id to notice.copy(status = status, handledBy = handledBy ?: notice.handledBy))
        }
    }

    internal fun clear() { current.value = emptyMap() }

    private fun ToolApproval.notice(status: ApprovalStatus) = ApprovalNotice(
        id, conversationId, agentId, status, description.ifBlank { summary }.ifBlank { approvalId }, createdAgent()?.name,
    )
}

// Approval IDs, unlike repeatable prompts, identify a single host decision.
internal const val APPROVAL_RESULTS = "approvalResults"

internal fun ConnectionOfflineStore.approvalResult(id: String): ApprovalStatus? =
    getText(APPROVAL_RESULTS, id)?.let(ApprovalStatus::valueOf)

internal fun approvalStatus(outcome: String?) = when (outcome) {
    "allowed" -> ApprovalStatus.ALLOWED
    "denied" -> ApprovalStatus.DENIED
    "expired" -> ApprovalStatus.EXPIRED
    "withdrawn" -> ApprovalStatus.WITHDRAWN
    else -> ApprovalStatus.UNKNOWN
}
