package com.lumenopen.lumenbox.contract

import com.lumenopen.lumenbox.generated.infrastructure.Serializer
import com.lumenopen.lumenbox.generated.models.InboxApproval
import com.lumenopen.lumenbox.generated.models.InboxCloseProposal
import com.lumenopen.lumenbox.generated.models.InboxDraft
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.generated.models.InboxQuestion
import com.lumenopen.lumenbox.generated.models.InboxSecret
import com.lumenopen.lumenbox.generated.models.Meta
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json

/**
 * The vendored contract package (`contracts/lumenbox-contract`, docs/110 §6.1): the server's
 * `clients/contract/` at the version its manifest names. The models in
 * `com.lumenopen.lumenbox.generated.models` are made from its document; moving to a newer server is
 * a pull request that replaces the package, and this version with it.
 */
object VendoredContract {
    const val PACKAGE_NAME = "lumenbox-contract"

    /** The manifest's `version`: the pin. */
    const val PACKAGE_VERSION = "1.29.27"

    /** The `/api/v1` revision the package's document names (`Meta.api`). */
    const val API = "1.29"
}

object LumenBoxJson {
    /**
     * The app's JSON: a field this client does not know is ignored, and a null is left out rather
     * than sent (the server refuses what it does not name). Carries the adapters the generated
     * models' date-time fields need.
     */
    val default: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        serializersModule = Serializer.kotlinxSerializationAdapters
    }
}

/**
 * Forward-compatible string enum wrapper (`docs/106 §4.1`, `docs/110 §1`):
 * unknown server enum values decode into [Other] instead of failing deserialization.
 */
sealed interface OpenEnum<out T> {
    val rawValue: String

    data class Known<out T>(val value: T, override val rawValue: String) : OpenEnum<T>
    data class Other(override val rawValue: String) : OpenEnum<Nothing>
}

enum class InstallationMode(val wireName: String) {
    SINGLE_MACHINE("single-machine"),
    ORGANISATION("organisation");

    companion object {
        fun fromWire(raw: String): OpenEnum<InstallationMode> {
            val match = entries.firstOrNull { it.wireName == raw }
            return if (match != null) OpenEnum.Known(match, raw) else OpenEnum.Other(raw)
        }
    }
}

/** `Meta.installation.mode`, as the app's own [OpenEnum]. */
val Meta.installationMode: OpenEnum<InstallationMode>
    get() = InstallationMode.fromWire(installation.mode)

/**
 * Device credentials strictly forbid `"always"` standing approvals (`docs/106 §4.2`, `docs/110 §4.4`).
 * Only [ONCE] (`"once"`) and [SESSION] (`"session"`) exist on mobile clients.
 */
@Serializable
enum class ApprovalGrantScope(val wireName: String) {
    @SerialName("once") ONCE("once"),
    @SerialName("session") SESSION("session"),
}

/**
 * How the person unlocked the step-up key on this phone (`INV-2273`). The server is not told: it
 * checks the signature, not how the key was made (docs/110 §4.4), and `StepUpProof` on the wire is
 * `{ keyId, signature }` and nothing else. Kept here for the app's own records and tests.
 */
enum class StepUpAssuranceLevel(val wireName: String) {
    HARDWARE_BIOMETRIC("hardware_biometric"),
    DEVICE_CREDENTIAL("device_credential"),
    APP_EXPLICIT_CHALLENGE("app_explicit_challenge");

    companion object {
        fun fromWire(raw: String): OpenEnum<StepUpAssuranceLevel> {
            val match = entries.firstOrNull { it.wireName == raw }
            return if (match != null) OpenEnum.Known(match, raw) else OpenEnum.Other(raw)
        }
    }
}

/**
 * A step-up proof (`StepUpProof` in the contract): the registered key's signature over
 * `StepUpChallenge.canonicalPayload()`. What is sent is `keyId` and `signature`; how the person
 * unlocked the key stays on the phone ([assuranceLevel], [challengeConfirmationCode]).
 */
@Serializable
data class StepUpProof(
    val keyId: String,
    /** ECDSA P-256 over SHA-256, DER, base64url without padding. */
    val signatureBase64Url: String,
    @Transient val assuranceLevel: OpenEnum<StepUpAssuranceLevel>? = null,
    @Transient val challengeConfirmationCode: String? = null,
) {
    fun toWire(): com.lumenopen.lumenbox.generated.models.StepUpProof =
        com.lumenopen.lumenbox.generated.models.StepUpProof(keyId = keyId, signature = signatureBase64Url)
}

/**
 * One thing waiting on the person, as the app shows it: a view of the contract's `InboxItem`
 * (`docs/106 §4.2`, docs/110 §4). What is cached is the item as the server sent it, so an app that
 * learns a kind later maps what it already has; this is how it is read.
 *
 * `actions` is the server's word on what may be done with an item, and is not second-guessed:
 * `allow`/`deny` at `POST /approvals/{approval.id}`, `answer`/`approve`/`edit`/`reject`/`save`/
 * `dismiss` at `POST /inbox/{id}/answer`, `done`/`keep-open`/`put-off`/`stop` at
 * `POST /work/{workId}/decisions`, and nothing here for `open-on-page`.
 */
sealed interface InboxDecisionItem {
    /** The inbox item: what `POST /inbox/{id}/answer` names. For an approval, not the approval's own id. */
    val id: String
    val summary: String
    val wire: InboxItem

    val detail: String get() = wire.detail
    val actions: List<String> get() = wire.actions
    val stepUpRequired: Boolean get() = wire.stepUpRequired
    val agentId: String? get() = wire.agentId
    val agentName: String? get() = wire.agentName
    val workId: String? get() = wire.workId
    val conversationId: String? get() = wire.conversationId
    val deadline: String? get() = wire.deadline?.toString()
    val isDecision: Boolean get() = wire.decision

    /** Whether [action] is one of the item's `actions`. */
    fun may(action: String): Boolean = action in wire.actions

    /** `kind: approval`: a tool call about to leave the box or touch authority, answered at `POST /approvals/{approval.id}`. */
    data class ToolApproval(override val wire: InboxItem) : InboxDecisionItem {
        override val id: String get() = wire.id
        override val summary: String get() = wire.title
        /** The approval: what `POST /approvals/{id}` names. */
        val approvalId: String get() = wire.approval?.id ?: wire.id
        /** The action exactly as it will run: what consent is given to. */
        val description: String get() = wire.approval?.description ?: wire.detail
        val toolName: String get() = wire.approval?.action ?: "tool"
        val why: String? get() = wire.approval?.why
        val tier: String? get() = wire.approval?.tier
        /** `once`, and `session` unless only this one call may be allowed. */
        val scopes: List<String> get() = wire.approval?.scopes ?: listOf("once")
        val requestedAt: String? get() = wire.approval?.requestedAt?.toString()
    }

    /** `kind: outbox`: a draft about to be sent outside, answered at `POST /inbox/{id}/answer`. */
    data class OutboxDraft(override val wire: InboxItem) : InboxDecisionItem {
        override val id: String get() = wire.id
        override val summary: String get() = wire.title
        val channel: String get() = wire.draft?.kind ?: "other"
        val recipient: String? get() = wire.draft?.target
        val draftBody: String? get() = wire.draft?.body
        val why: String? get() = wire.draft?.why
        val background: String? get() = wire.draft?.background
    }

    /** `kind: question` or `paused`: answered with words, at `POST /inbox/{id}/answer`. */
    data class Question(override val wire: InboxItem) : InboxDecisionItem {
        override val id: String get() = wire.id
        override val summary: String get() = wire.title
        val options: List<String> get() = wire.question?.options.orEmpty()
        val allowFreeText: Boolean get() = true
        val fallback: String? get() = wire.question?.fallback
    }

    /** `kind: secret`: saved to the vault and nowhere else, at `POST /inbox/{id}/answer`. */
    data class SecretPrompt(override val wire: InboxItem) : InboxDecisionItem {
        override val id: String get() = wire.id
        override val summary: String get() = wire.title
        val secretName: String get() = wire.secret?.name ?: "SECRET"
        val hint: String? get() = wire.secret?.description ?: wire.detail
    }

    /** `kind: close-proposal`: decided at `POST /work/{workId}/decisions`. */
    data class CloseProposal(override val wire: InboxItem) : InboxDecisionItem {
        override val id: String get() = wire.id
        override val summary: String get() = wire.title
        val proposedBy: String? get() = wire.closeProposal?.by
        val reason: String? get() = wire.closeProposal?.reason
    }

    /** A run that stopped and wants a person: `exception`, `routine-paused`, `undeliverable`, `unanswered`. */
    data class ExceptionRecovery(override val wire: InboxItem) : InboxDecisionItem {
        override val id: String get() = wire.id
        override val summary: String get() = wire.title
        val errorCode: String? get() = wire.kind
    }

    /** A kind this client does not know, shown by its title and opened on the page. */
    data class Other(override val wire: InboxItem) : InboxDecisionItem {
        override val id: String get() = wire.id
        override val summary: String get() = wire.title
        val rawKind: String get() = wire.kind
    }

    companion object {
        fun from(wire: InboxItem): InboxDecisionItem = when (wire.kind) {
            "approval" -> ToolApproval(wire)
            "outbox" -> OutboxDraft(wire)
            "question", "paused" -> Question(wire)
            "secret" -> SecretPrompt(wire)
            "close-proposal" -> CloseProposal(wire)
            "exception", "routine-paused", "undeliverable", "unanswered" -> ExceptionRecovery(wire)
            else -> Other(wire)
        }
    }
}

/** What a device is woken for, as the server says it (`GET /api/v1/notifications/{seq}`, docs/110 §5.1). */
data class WakeNotification(
    val seq: Long,
    /** The inbox item; for `kind: work`, the work's id. */
    val itemId: String,
    val kind: String,
    val title: String,
    val body: String,
    val at: String,
    val workId: String? = null,
    val workState: String? = null,
) {
    /** The inbox item to open, when the wake is about one. */
    val inboxId: String? get() = itemId.takeIf { kind != "work" }
    val targetWorkId: String? get() = if (kind == "work") workId?.takeIf { it.isNotBlank() } ?: itemId else workId
}

@Serializable
data class WakePayload(
    val connId: String,
    val seq: Long,
)

@Serializable
data class ApiErrorEnvelope(
    val code: String,
    val error: String,
    val requestId: String? = null,
) {
    val isAccessRemoved: Boolean get() = code == "access-removed"

    companion object {
        /** The refusal in a body, when it is one. */
        fun inBody(body: ByteArray): ApiErrorEnvelope? = runCatching {
            LumenBoxJson.default.decodeFromString(serializer(), body.toString(Charsets.UTF_8))
        }.getOrNull()
    }
}

class ApiEnvelopeException(val statusCode: Int, val envelope: ApiErrorEnvelope) :
    RuntimeException("HTTP $statusCode (${envelope.code}): ${envelope.error}")

internal class HttpStatusException(val statusCode: Int, message: String) : IllegalStateException(message)
