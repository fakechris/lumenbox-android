package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.generated.models.Board
import com.lumenopen.lumenbox.generated.models.BoardColumn
import com.lumenopen.lumenbox.generated.models.Conversation
import com.lumenopen.lumenbox.generated.models.Deliverable
import com.lumenopen.lumenbox.generated.models.DeliverableRef
import com.lumenopen.lumenbox.generated.models.Message
import com.lumenopen.lumenbox.generated.models.Work
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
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
        cards = if (card != null && card.closed != true) {
            listOf(
                ShowUiCard(
                    cardId = card.surfaceId,
                    title = card.title ?: "",
                    body = card.a2ui,
                    actions = cardActionsFromA2ui(card.a2ui),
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
    )
}

fun Work.toDomain(): WorkItemSummary = WorkItemSummary(
    id = id,
    title = title,
    state = WorkStateKind.fromWire(state),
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

/**
 * The actions a card offers, read from its A2UI (a JSON array in a string): every object that
 * carries an `action` gives one, named as the card names it (`CardAction.action`), and labelled by
 * the `text`, `label` or `title` nearest to it. A card that names none has none to press.
 */
internal fun cardActionsFromA2ui(a2ui: String): List<ShowUiCardAction> {
    val root = runCatching { LumenBoxJson.default.parseToJsonElement(a2ui) }.getOrNull() ?: return emptyList()
    val found = LinkedHashMap<String, String>()

    fun ownText(obj: JsonObject): String? =
        listOf("text", "label", "title").firstNotNullOfOrNull { key ->
            (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        }

    fun walk(element: JsonElement, inherited: String?) {
        when (element) {
            is JsonObject -> {
                val text = ownText(element) ?: inherited
                when (val action = element["action"]) {
                    is JsonPrimitive -> action.contentOrNull?.takeIf { it.isNotBlank() }?.let { found.putIfAbsent(it, text ?: it) }
                    is JsonObject -> {
                        val name = (listOf("name", "type").firstNotNullOfOrNull { key -> (action[key] as? JsonPrimitive)?.contentOrNull })
                        if (!name.isNullOrBlank()) found.putIfAbsent(name, text ?: name)
                    }
                    else -> Unit
                }
                for ((_, value) in element) walk(value, text)
            }
            is JsonArray -> for (value in element) walk(value, inherited)
            else -> Unit
        }
    }
    walk(root, null)
    return found.map { (actionId, label) -> ShowUiCardAction(actionId = actionId, label = label) }
}
