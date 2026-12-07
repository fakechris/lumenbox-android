package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.OpenEnum

/**
 * Work items and their deliverables for the `AgentWork` tests, in the shape the board reads them.
 */
fun workItem(
    id: String,
    title: String = id,
    state: OpenEnum<WorkStateKind> = OpenEnum.Known(WorkStateKind.DOING, "doing"),
    conversationId: String? = null,
    waitsOnMe: Boolean = false,
    waitKind: String? = null,
    agentId: String? = null,
    agentName: String? = null,
    deliverables: List<DeliverableMetadata> = emptyList(),
    parentId: String? = null,
    topLevelId: String? = id,
    due: String? = null,
    createdAt: String? = "2026-11-28T09:00:00Z",
    updatedAt: String = "2026-11-28T10:00:00Z",
): WorkItemSummary = WorkItemSummary(
    id = id,
    title = title,
    state = state,
    conversationId = conversationId,
    waitsOnMe = waitsOnMe,
    waitKind = waitKind,
    agentId = agentId,
    agentName = agentName,
    deliverables = deliverables,
    deliverableIds = deliverables.map { it.id },
    parentId = parentId,
    topLevelId = topLevelId,
    due = due,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun deliverable(
    id: String,
    title: String,
    createdAt: String = "2026-11-28T09:00:00Z",
    conversationId: String? = null,
): DeliverableMetadata = DeliverableMetadata(
    id = id,
    title = title,
    mimeType = "text/markdown",
    workId = null,
    conversationId = conversationId,
    createdAt = createdAt,
)

/** A state this client does not know yet. */
fun unknownState(raw: String = "waiting-on-something-new"): OpenEnum<WorkStateKind> = OpenEnum.Other(raw)
