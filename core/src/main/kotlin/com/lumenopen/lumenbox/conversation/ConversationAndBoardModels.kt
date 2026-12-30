package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.OpenEnum
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

enum class MessageRole(val wireName: String) {
    USER("user"),
    ASSISTANT("assistant"),
    SYSTEM("system");

    companion object {
        fun fromWire(raw: String): OpenEnum<MessageRole> {
            val match = entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) }
            return if (match != null) OpenEnum.Known(match, raw) else OpenEnum.Other(raw)
        }
    }
}

object MessageRoleOpenSerializer : KSerializer<OpenEnum<MessageRole>> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("OpenEnum.MessageRole", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): OpenEnum<MessageRole> =
        MessageRole.fromWire(decoder.decodeString())

    override fun serialize(encoder: Encoder, value: OpenEnum<MessageRole>) {
        encoder.encodeString(value.rawValue)
    }
}

enum class ToolRunStatus(val wireName: String) {
    RUNNING("running"),
    COMPLETED("completed"),
    FAILED("failed"),
    AWAITING_APPROVAL("awaiting_approval");

    companion object {
        fun fromWire(raw: String): OpenEnum<ToolRunStatus> {
            val match = entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) }
            return if (match != null) OpenEnum.Known(match, raw) else OpenEnum.Other(raw)
        }
    }
}

object ToolRunStatusOpenSerializer : KSerializer<OpenEnum<ToolRunStatus>> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("OpenEnum.ToolRunStatus", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): OpenEnum<ToolRunStatus> =
        ToolRunStatus.fromWire(decoder.decodeString())

    override fun serialize(encoder: Encoder, value: OpenEnum<ToolRunStatus>) {
        encoder.encodeString(value.rawValue)
    }
}

/** The board's states, as the contract names them (`Work.state`, `Board.columns`). */
enum class WorkStateKind(val wireName: String) {
    /** Asked for, not started. */
    OPEN("open"),
    /** Being worked on. */
    DOING("doing"),
    /** Waiting on something or somebody; `waitsOnMe` says whether that is the person. */
    BLOCKED("blocked"),
    /** Done, waiting to be accepted. */
    REVIEW("review"),
    DONE("done"),
    /** Given up. */
    DROPPED("dropped");

    companion object {
        fun fromWire(raw: String): OpenEnum<WorkStateKind> {
            val match = entries.firstOrNull { it.wireName == raw }
            return if (match != null) OpenEnum.Known(match, raw) else OpenEnum.Other(raw)
        }
    }
}

object WorkStateKindOpenSerializer : KSerializer<OpenEnum<WorkStateKind>> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("OpenEnum.WorkStateKind", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): OpenEnum<WorkStateKind> =
        WorkStateKind.fromWire(decoder.decodeString())

    override fun serialize(encoder: Encoder, value: OpenEnum<WorkStateKind>) {
        encoder.encodeString(value.rawValue)
    }
}

enum class AttachmentMediaKind(val wireName: String) {
    IMAGE("image"),
    VOICE("voice"),
    FILE("file");

    companion object {
        fun infer(explicitKind: String?, mimeType: String): AttachmentMediaKind {
            when (explicitKind?.lowercase()) {
                "image" -> return IMAGE
                "voice", "audio" -> return VOICE
                "file" -> return FILE
            }
            val lowerMime = mimeType.lowercase()
            return when {
                lowerMime.startsWith("image/") -> IMAGE
                lowerMime.startsWith("audio/") -> VOICE
                else -> FILE
            }
        }
    }
}

@Serializable
data class AttachmentSummary(
    val id: String,
    val name: String,
    val mimeType: String,
    val kind: String = AttachmentMediaKind.infer(null, mimeType).wireName,
    val sizeBytes: Long? = null,
    val attachmentId: String? = null,
    val deliverableId: String? = null,
    val unavailable: Boolean = false,
    val unavailableReason: String? = null,
)

@Serializable
data class ToolTimelineEntry(
    val id: String,
    val name: String,
    @Serializable(with = ToolRunStatusOpenSerializer::class)
    val status: OpenEnum<ToolRunStatus>,
    val summary: String? = null,
)

@Serializable
data class ShowUiCardAction(
    val actionId: String,
    val label: String,
    val style: String? = null,
)

@Serializable
data class ShowUiCard(
    val cardId: String,
    val title: String,
    val body: String? = null,
    val actions: List<ShowUiCardAction> = emptyList(),
    val closed: Boolean = false,
)

@Serializable
data class ConversationSummary(
    val id: String,
    val title: String,
    val agentId: String,
    val agentName: String? = null,
    val updatedAt: String? = null,
    val running: Boolean = false,
    /** `main`: the agent's own chat. `chat`: an outside chat's. `other`: another thread. */
    val kind: String? = null,
    /** Whether this credential may send in it. */
    val canWrite: Boolean = true,
    val mainConversationId: String? = null,
)

/**
 * A message as the app draws it, from the contract's `Message`. `role` is derived from `kind`:
 * a person's words, an agent's (a teammate's too), or a notice. An agent's words beside its steps
 * (`aside`) are shown as thinking; a turn that ended (`status`) is a system line.
 */
@Serializable
data class CommittedMessage(
    val id: String,
    val conversationId: String,
    val clientMessageId: String? = null,
    @Serializable(with = MessageRoleOpenSerializer::class)
    val role: OpenEnum<MessageRole>,
    val text: String,
    val thinking: String? = null,
    val createdAt: String,
    val attachments: List<AttachmentSummary> = emptyList(),
    val toolCalls: List<ToolTimelineEntry> = emptyList(),
    val cards: List<ShowUiCard> = emptyList(),
    val deliverableIds: List<String> = emptyList(),
    val pendingSend: Boolean = false,
    /** The contract's `kind`, as sent: a client built without it still draws the message. */
    val kind: String? = null,
    /** A `notice`: what started the turn. */
    val label: String? = null,
    /** Who it is from: a teammate's name, or the chat a person wrote in. */
    val from: String? = null,
    /** A `question` the agent asked. */
    val question: String? = null,
    val sentIds: List<String> = emptyList(),
    val fileReferences: List<com.lumenopen.lumenbox.generated.models.MessageFileReference> = emptyList(),
    val sidePoint: String? = null,
    val sidechats: List<com.lumenopen.lumenbox.generated.models.SidechatLink> = emptyList(),
    @kotlinx.serialization.Transient
    val pendingDelivery: PendingMessageDelivery? = null,
)

sealed interface PendingMessageDelivery {
    data object Queued : PendingMessageDelivery
    data object Unconfirmed : PendingMessageDelivery
    data class Failed(val problem: PendingUploadProblem, val reason: String? = null) : PendingMessageDelivery
}

@Serializable
enum class PendingUploadProblem(val canRetry: Boolean) {
    SANDBOX_NOT_RUNNING(true),
    MODEL_NOT_CONFIGURED(true),
    UPLOADS_REJECTED(true),
    SOURCE_MISSING(false),
    DELIVERY_UNCONFIRMED(false),
    REFUSED(false),
}

data class LiveTurnDraft(
    val conversationId: String,
    val turnId: String,
    val thinkingText: String = "",
    val responseText: String = "",
    val toolCalls: List<ToolTimelineEntry> = emptyList(),
    val cards: List<ShowUiCard> = emptyList(),
    val isRunning: Boolean = true,
)

@Serializable
data class WorkItemSummary(
    val id: String,
    val title: String,
    @Serializable(with = WorkStateKindOpenSerializer::class)
    val state: OpenEnum<WorkStateKind>,
    val agentId: String? = null,
    val agentName: String? = null,
    val conversationId: String? = null,
    /** Whether the person owes something on it now: an answer, a review, a decision. */
    val waitsOnMe: Boolean = false,
    /** What the person owes, when `waitsOnMe`: `question`, `review`, `close-proposal`, ... */
    val waitKind: String? = null,
    val waitReason: String? = null,
    val waitEndsWhen: String? = null,
    val summary: String? = null,
    val description: String? = null,
    val deliverableIds: List<String> = emptyList(),
    val deliverables: List<DeliverableMetadata> = emptyList(),
    /** The work this was made for, when it was made for another (`INV-2762`). */
    val parentId: String? = null,
    /** The top-level work it belongs to: its own id when nothing made it. */
    val topLevelId: String? = null,
    /** When it is due, as given: a date or a time. */
    val due: String? = null,
    val createdAt: String? = null,
    val updatedAt: String,
    val displayState: String? = null,
    val activity: String? = null,
    val stage: String? = null,
    val needsPerson: Boolean? = null,
)

@Serializable
data class BoardColumnSnapshot(
    val id: String,
    val title: String,
    /** How much work is in the column; `cards` holds the first of it. The rest: `GET /work?state=`. */
    val total: Int = 0,
    val cards: List<WorkItemSummary> = emptyList(),
)

@Serializable
data class BoardSnapshot(
    val columns: List<BoardColumnSnapshot> = emptyList(),
    val updatedAt: String? = null,
)

@Serializable
data class DeliverableMetadata(
    val id: String,
    val title: String,
    val mimeType: String,
    val sizeBytes: Long? = null,
    val workId: String? = null,
    val conversationId: String? = null,
    val createdAt: String,
)

/** A deliverable and where its bytes are: the answer of `GET /api/v1/deliverables/{id}`. */
@Serializable
data class DeliverablePreviewTicket(
    val id: String,
    val title: String,
    val mimeType: String,
    val sizeBytes: Long? = null,
    val url: String,
    val expiresAt: String,
    val inlinePreviewText: String? = null,
    /** Hex; the link's answer carries the same in `X-Content-SHA256`. */
    val sha256: String? = null,
    val note: String? = null,
    val sourceAttachment: AttachmentSummary? = null,
)

/**
 * Staged local attachment selected via Photo Picker, SAF Document Picker, or Voice Recorder
 * before upload to `POST /api/v1/uploads`.
 */
data class LocalUploadAttachment(
    val localId: String,
    val fileName: String,
    val mimeType: String,
    val kind: AttachmentMediaKind = AttachmentMediaKind.infer(null, mimeType),
    val bytes: ByteArray,
)
