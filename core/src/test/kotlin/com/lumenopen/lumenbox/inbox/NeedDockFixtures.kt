package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.generated.models.InboxItem
import java.time.OffsetDateTime

/**
 * Inbox items for the ordering and dock tests, made in the contract's shape and read through
 * [InboxDecisionItem.from] like the app reads them.
 *
 * These carry the fields the ordering and the dock care about — the kind, the conversation, the
 * agent and the deadline — which the shared fixtures in `com.lumenopen.lumenbox.InboxItems` do
 * not.
 */
fun dockItem(
    id: String,
    kind: String = "question",
    title: String = id,
    conversationId: String? = null,
    agentId: String? = null,
    deadline: String? = null,
    // What the row offers and whether it is a decision at all (`INV-2762`); the work it is about.
    actions: List<String> = listOf("answer"),
    decision: Boolean = true,
    workId: String? = null,
): InboxDecisionItem = InboxDecisionItem.from(
    InboxItem(
        id = id,
        kind = kind,
        title = title,
        detail = title,
        decision = decision,
        actions = actions,
        stepUpRequired = false,
        conversationId = conversationId,
        agentId = agentId,
        deadline = deadline?.let { OffsetDateTime.parse(it) },
        workId = workId,
    )
)
