package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.generated.models.Board
import com.lumenopen.lumenbox.generated.models.BoardColumn
import com.lumenopen.lumenbox.generated.models.Conversation
import com.lumenopen.lumenbox.generated.models.Deliverable
import com.lumenopen.lumenbox.generated.models.DeliverableRef
import com.lumenopen.lumenbox.generated.models.Message
import com.lumenopen.lumenbox.generated.models.Work
import java.time.OffsetDateTime

/** The contract's times as this app keeps and sorts them: UTC, to the instant. */
fun OffsetDateTime.isoInstant(): String = toInstant().toString()

fun OffsetDateTime?.isoInstantOrNull(): String? = this?.toInstant()?.toString()

/** The time a thing without one gets, so it sorts first rather than last. */
internal val EARLIEST_INSTANT: String = java.time.Instant.EPOCH.toString()

fun Conversation.toDomain(): ConversationSummary = ConversationSummary(
    id = id,
    title = title,
    agentId = agentId,
    agentName = agentName,
    updatedAt = updatedAt.isoInstantOrNull(),
    running = running,
    kind = kind,
    canWrite = canWrite,
    mainConversationId = mainConversationId,
)

/** Whose words a message is, from its `kind`. A kind this client does not know is drawn as the agent's. */
fun messageRoleFor(kind: String?): OpenEnum<MessageRole> {
    val role = when (kind) {
        "person" -> MessageRole.USER
        "notice", "status" -> MessageRole.SYSTEM
        else -> MessageRole.ASSISTANT
    }
    return OpenEnum.Known(role, role.wireName)
}

fun Message.toDomain(): CommittedMessage {
    val isAside = aside == true
    val words = text.orEmpty()
    return CommittedMessage(
        id = id,
        conversationId = conversationId,
        clientMessageId = null,
        role = messageRoleFor(kind),
        sidePoint = sidePoint?.takeIf { kind == "person" || kind == "agent" },
        sidechats = sidechats.orEmpty(),
        text = if (isAside) "" else words,
        thinking = if (isAside) words else null,
        createdAt = at.isoInstantOrNull() ?: EARLIEST_INSTANT,
        attachments = attachments?.map { file ->
            AttachmentSummary(
                id = file.id,
                name = file.name,
                mimeType = file.mimeType ?: "application/octet-stream",
                sizeBytes = file.sizeBytes,
                attachmentId = file.id,
                deliverableId = file.deliverableId,
                unavailable = file.unavailable == true,
                unavailableReason = file.unavailableReason,
            )
        } ?: files.orEmpty().mapIndexed { index, name ->
            AttachmentSummary(id = "legacy:$index", name = name, mimeType = "application/octet-stream", unavailable = true)
        },
        toolCalls = if (kind == "steps") {
            steps.orEmpty().mapIndexed { index, line ->
                ToolTimelineEntry(id = "$id#$index", name = line, status = OpenEnum.Known(ToolRunStatus.COMPLETED, ToolRunStatus.COMPLETED.wireName), summary = line)
            }
        } else {
            emptyList()
        },
        cards = if (card != null) {
            listOf(
                ShowUiCard(
                    cardId = card.surfaceId,
                    title = card.title ?: "",
                    body = card.a2ui,
                    closed = card.closed == true,
                ),
            )
        } else {
            emptyList()
        },
        deliverableIds = emptyList(),
        pendingSend = false,
        kind = kind,
        label = label,
        from = from,
        question = question?.question,
        sentIds = sentIds.orEmpty(),
        fileReferences = if (kind == "agent") fileReferences.orEmpty() else emptyList(),
    )
}

fun Work.toDomain(): WorkItemSummary = WorkItemSummary(
    id = id,
    title = title,
    state = WorkStateKind.fromWire(state),
    displayState = displayState,
    activity = activity,
    stage = stage,
    needsPerson = needsPerson,
    agentId = agentId,
    agentName = agentName,
    conversationId = conversationId,
    waitsOnMe = waitsOnMe,
    waitKind = waitKind,
    waitReason = waitReason,
    waitEndsWhen = waitEndsWhen,
    summary = summary,
    description = description,
    deliverableIds = deliverableIds,
    deliverables = deliverables.orEmpty().map { it.toDomain(workId = id) },
    parentId = parentId,
    topLevelId = topLevelId,
    due = due,
    createdAt = createdAt.isoInstantOrNull(),
    updatedAt = updatedAt.isoInstant(),
)

fun BoardColumn.toDomain(): BoardColumnSnapshot = BoardColumnSnapshot(
    id = id,
    title = title,
    total = total,
    cards = cards.map { it.toDomain() },
)

fun Board.toDomain(): BoardSnapshot = BoardSnapshot(columns = columns.map { it.toDomain() })

/** `GET /api/v1/deliverables/{id}` answers with the link itself. */
fun Deliverable.toDomain(): DeliverablePreviewTicket = DeliverablePreviewTicket(
    id = id,
    title = name,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    url = url,
    expiresAt = urlExpiresAt.isoInstant(),
    sha256 = sha256,
    note = note,
)

fun DeliverableRef.toDomain(workId: String?): DeliverableMetadata = DeliverableMetadata(
    id = id,
    title = name,
    mimeType = "application/octet-stream",
    sizeBytes = sizeBytes,
    workId = workId,
    conversationId = null,
    createdAt = at.isoInstant(),
)
