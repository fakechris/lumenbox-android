package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.relay.NoiseRelayException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.contract.ApprovalGrantScope
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.StepUpProof
import com.lumenopen.lumenbox.generated.models.ApprovalDecision
import com.lumenopen.lumenbox.generated.models.DecisionAck
import com.lumenopen.lumenbox.generated.models.InboxReceiptPage
import com.lumenopen.lumenbox.generated.models.InboxAnswer
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.generated.models.InboxReply
import com.lumenopen.lumenbox.generated.models.InboxReplyAck
import com.lumenopen.lumenbox.generated.models.InboxReplyDecision
import com.lumenopen.lumenbox.generated.models.WorkDecision
import com.lumenopen.lumenbox.security.StepUpAuthenticationException
import com.lumenopen.lumenbox.security.StepUpChallenge
import com.lumenopen.lumenbox.security.StepUpProblem
import com.lumenopen.lumenbox.storage.ConnectionOfflineStore
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.OutboundActionDraft
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock

sealed interface ToolApprovalDecision {
    /** Mobile device credentials strictly grant only [ApprovalGrantScope.ONCE] or [ApprovalGrantScope.SESSION]. */
    data class Allow(val scope: ApprovalGrantScope) : ToolApprovalDecision
    data class Deny(val reason: String? = null) : ToolApprovalDecision

    /** The step-up text's `decision`: `allow:once`, `allow:session`, or `deny`. */
    fun canonicalDecisionTag(): String = when (this) {
        is Allow -> StepUpChallenge.allowDecision(scope)
        is Deny -> "deny"
    }
}

/** `WorkDecision.decision`, as the contract names them (`POST /api/v1/work/{id}/decisions`). */
enum class WorkResolutionKind(val wireName: String) {
    /** Count it as done; for a proposal to close, accept it. */
    COUNT_AS_DONE("done"),

    /** Refuse a proposal to close it. */
    KEEP_OPEN("keep-open"),

    /** Ask again at `until`. */
    PUT_OFF("put-off"),

    /** Stop it and drop it. */
    STOP("stop"),
}

class ReconnectedInbox(
    val items: List<InboxDecisionItem>?,
    private val deliveredDecisions: Map<String, String>,
    val rejectedDecisionIds: Set<String>,
) {
    val deliveredDecisionIds: Set<String> get() = deliveredDecisions.keys
    val deliveredItemIds: Set<String> get() = deliveredDecisions.values.toSet()
}

/** The current enterprise session's decision was saved before its network send was interrupted. */
class InboxDecisionQueuedException(val clientMessageId: String, cause: IOException) :
    IOException("Decision waiting to send", cause)

enum class ReplyRecoveryAction(val wireName: String, val offer: String) {
    RESEND("resend", "resend-reply"),
    DISCARD("discard", "discard-reply"),
}

/**
 * Why the phone refuses to answer an inbox item here (`INV-2764`): one case per sentence the app
 * turns into words from resources. `InboxRefusedException.message` stays a short English log line.
 */
enum class InboxRefusal {
    /** The item does not offer `allow`, so allowing is not asked for here. */
    ALLOW_NOT_OFFERED,

    /** The item does not offer `deny`, so refusing is not asked for here. */
    DENY_NOT_OFFERED,

    /** The item may be allowed `once` only, so a session grant is not offered. */
    ONLY_ONCE,

    /** The item does not offer `answer`, so answering is not asked for here. */
    ANSWER_NOT_OFFERED,

    /** The draft does not offer `approve`, so confirming it is not asked for here. */
    APPROVE_NOT_OFFERED,

    /** The draft does not offer `reject`, so refusing it is not asked for here. */
    REJECT_NOT_OFFERED,

    /** Refusing a draft requires a reason. */
    REJECTION_REASON_REQUIRED,

    /** The reason is longer than the inbox answer contract accepts. */
    REJECTION_REASON_TOO_LONG,

    /** The draft does not offer `edit`, so rewriting it is not asked for here. */
    EDIT_NOT_OFFERED,

    /** The item does not offer `dismiss`, so putting it aside is not asked for here. */
    DISMISS_NOT_OFFERED,

    /** The secret is not saved here: only an admin can save it, on the page. */
    SECRET_NOT_OFFERED_HERE,

    /** The secret's characters are empty, so there is nothing to save. */
    SECRET_EMPTY,

    /** Offline: a secret is never written to local cache, so it cannot be saved now. */
    SECRET_OFFLINE,
}

/** A decision the phone refuses to make here; `message` names the reason, for logs and tests. */
class InboxRefusedException(val reason: InboxRefusal) : RuntimeException("inbox: ${reason.name}")

/**
 * The server refused a decision about work — `decision-refused`, HTTP 409 (`INV-2762`). [reason]
 * is the server's own sentence, in the person's language already; it is shown as it is.
 */
class WorkDecisionRefusedException(val reason: String, val statusCode: Int) :
    RuntimeException("work decision refused (HTTP $statusCode)")

fun interface StepUpChallengeAuthenticator {
    /**
     * Unlocks the step-up key and signs [challenge]; throws when the person declines or cannot.
     * [item] is what is being answered, for the prompt's words.
     */
    suspend fun authenticateAndSign(challenge: StepUpChallenge, item: InboxDecisionItem?): StepUpProof
}

/**
 * The person's inbox (`docs/106 §4.2`, `docs/110 §1, §4.4`, INV-2256), answered as the contract
 * says each kind is (`src/web/client-api/inbox.ts`):
 * - an approval at `POST /api/v1/approvals/{approval.id}` with `ApprovalDecision`; only `once` or
 *   `session` are ever asked for, never `"always"`, and only those the item offers;
 * - a draft, a question and a secret at `POST /api/v1/inbox/{id}/answer` with `InboxAnswer`, and only
 *   the actions the item's `actions` names;
 * - a proposal about work at `POST /api/v1/work/{workId}/decisions` with `WorkDecision`.
 *
 * Allowing or approving what leaves the box or touches authority needs a proof from the device's
 * registered key over the server's own text (`StepUpChallenge`); refusing never does. A secret goes
 * straight to the vault and is never written to local disk or the offline queue. Other decisions
 * wait in the idempotent outbound queue, so a subway ride retries safely under the same key.
 *
 * Works identically over Personal Mac (`EncryptedRelayTransport.overMux`) and Organisation
 * (`DirectHttpsTransport`).
 */
class NeedsYouInboxCoordinator(
    private val connectionId: String,
    private val store: InstallationStore,
    private val transportProvider: () -> ApiTransport?,
    private val stepUpAuthenticator: StepUpChallengeAuthenticator? = null,
    private val clockEpochSeconds: () -> Long = { System.currentTimeMillis() / 1_000L },
    /** This device's credential id, the `deviceId` of its sign-in: the first line the step-up text binds. */
    private val deviceIdProvider: () -> String? = { null },
    private val organisationSessionId: String? = null,
    private val decisionLanguageTag: () -> String? = { null },
) {
    companion object {
        const val MAX_OUTBOX_REJECTION_REASON_LENGTH = 1_000

        private const val INBOX_ETAG_TABLE = "inboxSnapshot"
        private const val INBOX_ETAG_ROW = "complete-etag"
        private const val ORG_META_TABLE = "orgMeta"
        private const val DEVICE_ID_ROW = "selfDeviceId"
        private const val INBOX_PAGE = 100
        private const val DEFAULT_PUT_OFF_SECONDS = 24L * 3600

        /**
         * Another installation's cached inbox, read without building a coordinator of its own
         * (`INV-2760`): the box over every installation reads each installation's cache in turn.
         * An installation that has no cache on this phone has nothing cached: nothing.
         */
        fun readCachedItemsOf(store: InstallationStore, connectionId: String): List<InboxDecisionItem> {
            val offline = runCatching { store.openOfflineStore(connectionId) }.getOrNull() ?: return emptyList()
            return InboxCache.views(offline)
        }
    }

    val approvals = ApprovalState()
    val installationName get() = store.findById(connectionId)?.displayName

    private val receiptLock = kotlinx.coroutines.sync.Mutex()
    private var receiptCursor = 0L

    private fun recordApproval(offline: ConnectionOfflineStore, id: String, status: ApprovalStatus) {
        val previous = offline.approvalResult(id)
        if (previous != status && (status != ApprovalStatus.UNKNOWN || previous == null)) {
            offline.putText(APPROVAL_RESULTS, id, status.name)
        }
        approvals.settle(id, offline.approvalResult(id) ?: ApprovalStatus.UNKNOWN)
    }

    private fun recordAck(offline: ConnectionOfflineStore, id: String, path: String, body: ByteArray) {
        val ack = runCatching { decode(DecisionAck.serializer(), body) }.getOrNull()
        val outcome = ack?.takeIf { path == "/api/v1/approvals/${urlEncodePath(it.id)}" }?.outcome
        recordApproval(offline, id, approvalStatus(outcome))
    }

    /** The ledger is independent of inbox pagination. Only its approval outcomes survive a restart. */
    private suspend fun syncReceipts(
        offline: ConnectionOfflineStore,
        transport: ApiTransport,
        known: Map<String, InboxDecisionItem.ToolApproval> = emptyMap(),
    ) = receiptLock.withLock {
        try {
            while (true) {
                val response = transport.send(TransportRequest(
                    method = "GET", path = "/api/v1/inbox/receipts?since=$receiptCursor", headers = decisionHeaders(),
                ))
                if (response.statusCode !in 200..299 && ApiErrorEnvelope.inBody(response.body) == null) {
                    if (response.statusCode in setOf(401, 403)) {
                        throw ApiEnvelopeException(response.statusCode, ApiErrorEnvelope("forbidden", ""))
                    }
                    break
                }
                throwIfError(response.statusCode, response.body)
                val page = decode(InboxReceiptPage.serializer(), response.body)
                if (page.reset && page.durableSeq < receiptCursor && receiptCursor > 0) {
                    receiptCursor = 0
                    continue
                }
                page.items.filter { it.kind == "approval" && it.itemId.startsWith("approval:") }.forEach {
                    val status = approvalStatus(it.outcome)
                    recordApproval(offline, it.itemId, status)
                    known[it.itemId]?.let { item -> approvals.publish(item, status) }
                    approvals.settle(it.itemId, status, it.by.name?.takeIf(String::isNotBlank))
                }
                if (page.durableSeq <= receiptCursor) break
                receiptCursor = page.durableSeq
                if (!page.hasMore) break
            }
        } catch (err: CancellationException) {
            throw err
        } catch (err: ApiEnvelopeException) {
            if (err.envelope.isAccessRemoved || err.statusCode in setOf(401, 403)) {
                approvals.clear()
                throw err
            }
        } catch (_: IOException) {
            // Older hosts and interrupted reads leave the result unconfirmed.
        } catch (_: kotlinx.serialization.SerializationException) {
            // A malformed response is not evidence of approval.
        }
    }

    suspend fun reconcileApprovals(previous: List<InboxDecisionItem>): List<InboxDecisionItem> {
        val transport = transportProvider() ?: return readCachedItems()
        val offline = openDecisionStore()
        val known = (previous + readCachedItems()).filterIsInstance<InboxDecisionItem.ToolApproval>().distinctBy { it.id }
        if (known.isEmpty() && approvals.notices.value.isEmpty()) return readCachedItems()
        syncReceipts(offline, transport, known.associateBy { it.id })
        val gone = known.mapNotNull { item ->
            offline.approvalResult(item.id)?.let {
                approvals.publish(item, it)
                item.id
            }
        }
        if (gone.isNotEmpty()) removeItemsFromCache(gone.toSet())
        approvals.notices.value.keys.forEach { id ->
            offline.approvalResult(id)?.let { approvals.settle(id, it) }
        }
        val items = readCachedItems()
        val queued = offline.pendingOutboundActions().mapNotNull { it.inboxItemId }.toSet()
        for (item in known) {
            if (item.id in gone) continue
            if (item.id in queued) approvals.publish(item, ApprovalStatus.WAITING)
            else if (items.none { it.id == item.id }) approvals.publish(item, ApprovalStatus.UNKNOWN)
        }
        return items
    }

    fun readCachedItems(): List<InboxDecisionItem> = readCachedItemsOf(store, connectionId)

    /**
     * The cache as it can be read, or null when it cannot be — for a screen deciding what to show
     * once an attempt to answer is over (`INV-2584`). [readCachedItems] reads an installation whose
     * cache will not open as nothing cached, which is right for a box over every installation and
     * wrong here: that would take every card off the screen because the store did not answer.
     */
    fun readCachedItemsOrNull(): List<InboxDecisionItem>? =
        runCatching { InboxCache.views(store.openOfflineStore(connectionId)) }.getOrNull()

    /**
     * Reads `GET /api/v1/inbox`, all pages before publishing a count, sending `If-None-Match` when an
     * `ETag` is cached (`docs/106 §4.1`). What is kept is the items as the server sent them.
     */
    suspend fun refreshInbox(
        transport: ApiTransport? = transportProvider(),
        session: InstallationConnection? = null,
    ): List<InboxDecisionItem> {
        if (transport == null) return readCachedItems()
        fun <T> inSession(action: () -> T): T =
            if (session == null) action() else store.withCurrentDeviceSession(connectionId, session.connId, session.kind, action)

        val offline = inSession { store.openOfflineStore(connectionId) }
        val headers = LinkedHashMap<String, String>()
        headers["Accept"] = "application/json"
        offline.getText(INBOX_ETAG_TABLE, INBOX_ETAG_ROW)?.takeIf { it.isNotBlank() }?.let { etag ->
            headers["If-None-Match"] = etag
        }

        var etag: String? = null
        val answered = InboxCache.reading(
            connectionId,
            offline = offline,
            cache = { items, dropped ->
                inSession {
                    InboxCache.write(offline, items)
                    // An `ETag` names what the server sent, and is kept after what it names: a tag
                    // ahead of what is cached would have the server answer `304` for content this
                    // phone never got. When a card the server sent was dropped here — it was taken
                    // out while this read was out — what is cached is not what the tag names, and the
                    // tag must go: kept, the next read would be answered `304` for a list this phone
                    // is not showing.
                    if (dropped == 0 && !etag.isNullOrBlank()) {
                        etag?.takeIf { it.isNotBlank() }?.let { offline.putText(INBOX_ETAG_TABLE, INBOX_ETAG_ROW, it) }
                    } else {
                        offline.deleteRow(INBOX_ETAG_TABLE, INBOX_ETAG_ROW)
                    }
                }
            },
        ) {
            val res = transport.send(TransportRequest(method = "GET", path = "/api/v1/inbox?limit=$INBOX_PAGE", headers = headers))
            // `304`: the server has what is cached, and nothing new goes in.
            if (res.statusCode == 304) return@reading null
            throwIfError(res.statusCode, res.body)
            etag = res.headers["etag"]

            val first = decode(InboxPage.serializer(), res.body)
            val items = first.items.toMutableList()
            var cursor = first.nextCursor
            // A validator for page one cannot validate the rest of the list.
            if (cursor != null) etag = null
            val seen = mutableSetOf<String>()
            while (cursor != null) {
                if (!seen.add(cursor) || cursor.isBlank()) throw IOException()
                val next = transport.send(
                    TransportRequest(method = "GET", path = "/api/v1/inbox?limit=$INBOX_PAGE&cursor=${urlEncode(cursor)}", headers = mapOf("Accept" to "application/json"))
                )
                throwIfError(next.statusCode, next.body)
                val page = decode(InboxPage.serializer(), next.body)
                items += page.items
                cursor = page.nextCursor
            }
            items.distinctBy { it.id }
        }
        // `304`: what is cached is what the server has.
        if (answered == null) {
            return inSession {
                val cached = readCachedItems()
                store.updateNeedsYouCount(connectionId, cached.size)
                cached
            }
        }
        inSession { store.updateNeedsYouCount(connectionId, answered.size) }
        return answered.map { InboxDecisionItem.from(it) }
    }

    /**
     * Answers an approval (`POST /api/v1/approvals/{approval.id}`): `allow` with `once` or `session`,
     * or `deny`. Only what the item offers is asked for, and allowing what leaves the box or touches
     * authority carries a proof from the device's key over `allow:<scope>`.
     */
    suspend fun submitToolApproval(
        item: InboxDecisionItem.ToolApproval,
        decision: ToolApprovalDecision,
    ): Boolean {
        if (decision is ToolApprovalDecision.Allow && decision.scope.wireName !in item.scopes) {
            throw InboxRefusedException(InboxRefusal.ONLY_ONCE)
        }
        if (!approvals.start(listOf(item))) return false
        try {
            return sendApproval(item, decision)
        } finally {
            approvals.finish(setOf(item.id))
        }
    }

    private suspend fun sendApproval(item: InboxDecisionItem.ToolApproval, decision: ToolApprovalDecision): Boolean {
        val request = when (decision) {
            is ToolApprovalDecision.Allow -> {
                if (!item.may("allow")) throw InboxRefusedException(InboxRefusal.ALLOW_NOT_OFFERED)
                ApprovalDecision(
                    decision = "allow",
                    scope = decision.scope.wireName,
                    stepUp = if (item.stepUpRequired) {
                        proofFor(item, itemId = item.approvalId, decision = decision.canonicalDecisionTag(), detail = StepUpChallenge.DEFAULT_DETAIL)
                    } else {
                        null
                    },
                )
            }
            is ToolApprovalDecision.Deny -> {
                if (!item.may("deny")) throw InboxRefusedException(InboxRefusal.DENY_NOT_OFFERED)
                ApprovalDecision(decision = "deny", reason = decision.reason)
            }
        }
        return submitDurableAction(
            itemIdToRemove = item.id,
            kind = "tool_approval",
            path = "/api/v1/approvals/${urlEncodePath(item.approvalId)}",
            payloadJson = encode(ApprovalDecision.serializer(), request),
        )
    }

    /** Answers a question or a paused run with words (`InboxAnswer { action: answer, text }`). */
    suspend fun answerQuestion(
        item: InboxDecisionItem.Question,
        answerText: String,
    ) = answer(item, answerText)

    /**
     * Answers with words whatever offers `answer` (`InboxAnswer { action: answer }`): a question, a
     * paused chain, or a kind this phone knows by name only (`INV-2762`).
     */
    suspend fun answer(
        item: InboxDecisionItem,
        answerText: String,
    ) {
        val trimmed = answerText.trim()
        require(trimmed.isNotEmpty()) { "Answer must not be blank" }
        if (!item.may("answer")) throw InboxRefusedException(InboxRefusal.ANSWER_NOT_OFFERED)
        submitDurableAction(
            itemIdToRemove = item.id,
            kind = "question_answer",
            path = "/api/v1/inbox/${urlEncodePath(item.id)}/answer",
            payloadJson = encode(InboxAnswer.serializer(), InboxAnswer(action = "answer", text = trimmed)),
        )
    }

    /**
     * Approves a draft as it stands, or rejects it with a reason. Sending something outside the box
     * is stepped up; rejecting is not.
     */
    suspend fun decideOutboxDraft(
        item: InboxDecisionItem.OutboxDraft,
        approveSend: Boolean,
        rejectionReason: String? = null,
    ): Boolean {
        val request = if (approveSend) {
            if (!item.may("approve")) throw InboxRefusedException(InboxRefusal.APPROVE_NOT_OFFERED)
            InboxAnswer(
                action = "approve",
                stepUp = if (item.stepUpRequired) {
                    proofFor(item, itemId = item.id, decision = "approve", detail = StepUpChallenge.DEFAULT_DETAIL)
                } else {
                    null
                },
            )
        } else {
            if (!item.may("reject")) throw InboxRefusedException(InboxRefusal.REJECT_NOT_OFFERED)
            val reason = rejectionReason?.trim().orEmpty()
            if (reason.isEmpty()) throw InboxRefusedException(InboxRefusal.REJECTION_REASON_REQUIRED)
            if (reason.codePointCount(0, reason.length) > MAX_OUTBOX_REJECTION_REASON_LENGTH) {
                throw InboxRefusedException(InboxRefusal.REJECTION_REASON_TOO_LONG)
            }
            InboxAnswer(action = "reject", reason = reason)
        }
        return submitOutboxDecision(item, request)
    }

    /** Sends other words in the draft's place (`InboxAnswer { action: edit, body }`); always stepped up, over the words' digest. */
    suspend fun editOutboxDraft(
        item: InboxDecisionItem.OutboxDraft,
        newBody: String,
    ): Boolean {
        val words = newBody.trim()
        require(words.isNotEmpty()) { "An edit has words" }
        if (!item.may("edit")) throw InboxRefusedException(InboxRefusal.EDIT_NOT_OFFERED)
        val request = InboxAnswer(
            action = "edit",
            body = words,
            stepUp = proofFor(item, itemId = item.id, decision = "edit", detail = StepUpChallenge.wordsDigest(words)),
        )
        return submitOutboxDecision(item, request)
    }

    private suspend fun submitOutboxDecision(item: InboxDecisionItem.OutboxDraft, request: InboxAnswer): Boolean {
        val session = store.findById(connectionId)
        return try {
            submitDurableAction(
                itemIdToRemove = item.id,
                kind = "outbox_decision",
                path = "/api/v1/inbox/${urlEncodePath(item.id)}/answer",
                payloadJson = encode(InboxAnswer.serializer(), request),
            )
        } catch (err: ApiEnvelopeException) {
            if (err.statusCode == 404 && err.envelope.code == "api-not-found" && session != null) {
                try {
                    refreshInbox(session = session)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (refreshError: Exception) {
                    err.addSuppressed(refreshError)
                }
            }
            throw err
        }
    }

    /** Decides about the work an item is of (`WorkDecision`): done, keep open, put off until [until], or stop. */
    suspend fun resolveWorkItem(
        inboxItemId: String,
        workId: String,
        resolution: WorkResolutionKind,
        note: String? = null,
        until: String? = null,
    ) {
        submitWorkDecision(inboxItemId, workId, resolution, note, until)
    }

    /**
     * Decides about a piece of work from its detail, where there is no inbox item to take off the
     * list (`INV-2762`): the same four decisions, made the same way. `false` when it waits for the
     * network, as an answer here does. A refusal comes back as [WorkDecisionRefusedException].
     */
    suspend fun decideWork(
        workId: String,
        resolution: WorkResolutionKind,
        note: String? = null,
        until: String? = null,
    ): Boolean = submitWorkDecision(inboxItemId = null, workId, resolution, note, until)

    /**
     * Puts a thing aside as read (`InboxAnswer { action: dismiss }`), for what offers `dismiss`
     * (`INV-2762`). `false` when it waits for the network.
     */
    suspend fun dismissItem(item: InboxDecisionItem): Boolean {
        if (!item.may("dismiss")) throw InboxRefusedException(InboxRefusal.DISMISS_NOT_OFFERED)
        return submitDurableAction(
            itemIdToRemove = item.id,
            kind = "inbox_dismiss",
            path = "/api/v1/inbox/${urlEncodePath(item.id)}/answer",
            payloadJson = encode(InboxAnswer.serializer(), InboxAnswer(action = "dismiss")),
        )
    }

    suspend fun readUndeliveredReply(item: InboxDecisionItem): InboxReply {
        require(item.isDecision && item.may(InboxAction.READ_REPLY.wireName))
        val transport = transportProvider() ?: throw IOException()
        val response = transport.send(TransportRequest("GET", replyPath(item.id), mapOf("Accept" to "application/json")))
        checkReplyResponse(item.id, response)
        return decode(InboxReply.serializer(), response.body).also { check(it.id == item.id) }
    }

    suspend fun recoverUndeliveredReply(
        item: InboxDecisionItem,
        action: ReplyRecoveryAction,
        recoveryToken: String,
        idempotencyKey: String,
    ): InboxReplyAck {
        require(item.isDecision && item.may(action.offer))
        val transport = transportProvider() ?: throw IOException()
        val body = encode(InboxReplyDecision.serializer(), InboxReplyDecision(action.wireName, recoveryToken))
        val response = transport.send(TransportRequest(
            method = "POST",
            path = replyPath(item.id),
            headers = mapOf("Content-Type" to "application/json", "Accept" to "application/json"),
            body = body.toByteArray(StandardCharsets.UTF_8),
            idempotencyKey = idempotencyKey,
        ))
        checkReplyResponse(item.id, response)
        return decode(InboxReplyAck.serializer(), response.body).also {
            check(it.id == item.id)
            if (it.outcome == "sent" || it.outcome == "discarded") removeItemFromCache(item.id)
        }
    }

    private fun checkReplyResponse(itemId: String, response: TransportResponse) {
        if (response.saysRequestGone()) takeCardOutKeepingTheRefusal(itemId, response.statusCode, response.body)
        throwIfError(response.statusCode, response.body)
    }

    private fun replyPath(itemId: String): String = "/api/v1/inbox/${urlEncodePath(itemId)}/reply"

    private suspend fun submitWorkDecision(
        inboxItemId: String?,
        workId: String,
        resolution: WorkResolutionKind,
        note: String?,
        until: String?,
    ): Boolean {
        require(workId.isNotBlank()) { "workId must not be blank" }
        // `WorkDecision.until` is a time; asked again tomorrow when none is given.
        val putOffUntil = if (resolution == WorkResolutionKind.PUT_OFF) {
            runCatching { OffsetDateTime.parse(until) }.getOrNull()
                ?: Instant.ofEpochSecond(clockEpochSeconds() + DEFAULT_PUT_OFF_SECONDS).atOffset(ZoneOffset.UTC)
        } else {
            null
        }
        val request = WorkDecision(decision = resolution.wireName, until = putOffUntil, note = note)
        return submitDurableAction(
            itemIdToRemove = inboxItemId.orEmpty(),
            kind = "work_decision",
            path = "/api/v1/work/${urlEncodePath(workId)}/decisions",
            payloadJson = encode(WorkDecision.serializer(), request),
        )
    }

    /**
     * Saves a secret (`InboxAnswer { action: save, value }`, docs/110 §4.4): a planted value is an
     * effect, so the proof covers the value itself (the SHA-256 of it).
     * - Transmits straight to the server vault (`POST /api/v1/inbox/{id}/answer`).
     * - NEVER writes [secretChars] into local storage or the offline queue.
     * - Zeroes [secretChars] and intermediate byte buffers in `finally`.
     */
    suspend fun submitSecretDirectToVault(
        item: InboxDecisionItem.SecretPrompt,
        secretChars: CharArray,
    ) {
        if (secretChars.isEmpty()) throw InboxRefusedException(InboxRefusal.SECRET_EMPTY)
        if (!item.may("save")) throw InboxRefusedException(InboxRefusal.SECRET_NOT_OFFERED_HERE)
        val transport = transportProvider()
            ?: run {
                secretChars.fill('\u0000')
                throw InboxRefusedException(InboxRefusal.SECRET_OFFLINE)
        }

        var utf8SecretBytes: ByteArray? = null
        var bodyBytes: ByteArray? = null
        try {
            val byteBuf: ByteBuffer = StandardCharsets.UTF_8.encode(CharBuffer.wrap(secretChars))
            utf8SecretBytes = ByteArray(byteBuf.remaining()).also { byteBuf.get(it) }
            byteBuf.array().fill(0)

            val value = String(utf8SecretBytes, StandardCharsets.UTF_8)
            val request = InboxAnswer(
                action = "save",
                value = value,
                stepUp = proofFor(item, itemId = item.id, decision = "save", detail = StepUpChallenge.wordsDigest(value)),
            )
            bodyBytes = encode(InboxAnswer.serializer(), request).toByteArray(StandardCharsets.UTF_8)

            val res = transport.send(
                TransportRequest(
                    method = "POST",
                    path = "/api/v1/inbox/${urlEncodePath(item.id)}/answer",
                    headers = mapOf("Content-Type" to "application/json", "Accept" to "application/json"),
                    body = bodyBytes,
                    idempotencyKey = UUID.randomUUID().toString(),
                )
            )
            // `api-not-found` is the contract's whole 404 here: no such request, or none this
            // credential may read. Either way its card comes off this phone — not left as something
            // that can be submitted again, and refused again. The server's error still comes back.
            val gone = res.statusCode == 404 && ApiErrorEnvelope.inBody(res.body)?.code == "api-not-found"
            if (gone) takeCardOutKeepingTheRefusal(item.id, res.statusCode, res.body)
            throwIfError(res.statusCode, res.body)
            InboxCache.remove(store.openOfflineStore(connectionId), item.id)
            store.updateNeedsYouCount(connectionId, readCachedItems().size)
        } finally {
            secretChars.fill('\u0000')
            utf8SecretBytes?.fill(0)
            bodyBytes?.fill(0)
        }
    }

    /** Replays pending non-secret decisions queued while offline using their original `Idempotency-Key`. */
    suspend fun flushPendingDecisions(onReplayResult: (String, String, Boolean) -> Unit = { _, _, _ -> }): Int =
        replayPendingDecisions(onReplayResult).flushed

    data class DecisionReplay(val flushed: Int, val shouldRetry: Boolean = false)

    /** A worker needs to know why replay stopped, even if another queue or a later GET succeeds. */
    suspend fun replayPendingDecisions(
        onReplayResult: (String, String, Boolean) -> Unit = { _, _, _ -> },
    ): DecisionReplay {
        val transport = transportProvider() ?: return DecisionReplay(0)
        val offline = openDecisionStore()
        return offline.decisionOutboxMutex.withLock { flushPendingDecisions(offline, transport, onReplayResult = onReplayResult) }
    }

    /** Recover only decisions recorded for this signed-in device session, in their queued order. */
    suspend fun replayDecisionsAfterReconnect(): ReconnectedInbox? {
        val sessionId = organisationSessionId ?: return null
        val session = store.findById(connectionId)?.takeIf { it.connId == sessionId } ?: return null
        val transport = transportProvider() ?: return null
        val offline = openDecisionStore()
        val delivered = mutableMapOf<String, String>()
        val rejected = mutableSetOf<String>()
        val flushed = offline.decisionOutboxMutex.withLock {
            flushPendingDecisions(offline, transport, requireSession = true) { decisionId, itemId, accepted ->
                if (accepted) delivered[decisionId] = itemId else rejected.add(decisionId)
            }
        }.flushed
        if (flushed == 0 && rejected.isEmpty() && delivered.isEmpty()) return null
        val refreshed = when {
            flushed > 0 -> refreshInbox(transport, session = session)
            delivered.isNotEmpty() -> readCachedItems()
            else -> null
        }
        val stillPending = refreshed.orEmpty().mapTo(mutableSetOf()) { it.id }
        return store.withCurrentDeviceSession(connectionId, sessionId, session.kind) {
            ReconnectedInbox(refreshed, delivered.filterValues { it !in stillPending }, rejected)
        }
    }

    private fun openDecisionStore(): ConnectionOfflineStore {
        val sessionId = organisationSessionId ?: return store.openOfflineStore(connectionId)
        return store.withCurrentDeviceSession(connectionId, sessionId, InstallationConnection.Kind.ORGANISATION) {
            store.openOfflineStore(connectionId)
        }
    }

    private suspend fun flushPendingDecisions(
        offline: ConnectionOfflineStore,
        transport: ApiTransport,
        requireSession: Boolean = false,
        onReplayResult: (decisionId: String, itemId: String, accepted: Boolean) -> Unit,
    ): DecisionReplay {
        fun transient(status: Int) = status == 408 || status == 425 || status == 429 || status in 500..599
        var flushed = 0
        val actions = offline.pendingOutboundActions()
        val needsReceipts = actions.any {
            it.kind == "tool_approval" && it.inboxItemId != null && it.organisationSessionId == organisationSessionId
        }
        if (needsReceipts) syncReceipts(offline, transport)
        for (pending in actions) {
            // Conversation cards have their own sender and lock.
            if (pending.kind == "conversation_card_action") continue
            if ((requireSession || pending.organisationSessionId != null) &&
                pending.organisationSessionId != organisationSessionId
            ) continue
            val approvalId = pending.inboxItemId?.takeIf { pending.kind == "tool_approval" }
            if (approvalId != null && offline.approvalResult(approvalId) != null) {
                offline.acknowledgeOutboundAction(pending.clientMessageId)
                removeItemFromCache(approvalId)
                onReplayResult(pending.clientMessageId, approvalId, true)
                continue
            }
            val res = runCatching {
                transport.send(
                    TransportRequest(
                        method = "POST",
                        path = pending.path,
                        headers = decisionHeaders(),
                        body = pending.payloadJson.toByteArray(StandardCharsets.UTF_8),
                        idempotencyKey = pending.idempotencyKey,
                    )
                )
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) throw err
                val retry = when (err) {
                    is ApiEnvelopeException -> transient(err.statusCode)
                    is OrganisationAuthException -> err.httpStatus?.let(::transient) == true
                    is IOException, is NoiseRelayException -> true
                    is Exception -> false
                    else -> throw err
                }
                return DecisionReplay(flushed, retry)
            }
            if (approvalId != null && res.saysRequestGone()) {
                recordApproval(offline, approvalId, ApprovalStatus.UNKNOWN)
                removeItemFromCache(approvalId)
            }
            if (approvalId != null && res.statusCode in 200..299) {
                recordAck(offline, approvalId, pending.path, res.body)
                removeItemFromCache(approvalId)
            }
            if (res.statusCode in 400..499 && !transient(res.statusCode)) {
                pending.inboxItemId?.let { onReplayResult(pending.clientMessageId, it, false) }
            }
            if (res.statusCode in 200..299 || res.statusCode == 409) {
                offline.acknowledgeOutboundAction(pending.clientMessageId)
                flushed += 1
                if (res.statusCode in 200..299) {
                    pending.inboxItemId?.let { onReplayResult(pending.clientMessageId, it, true) }
                }
            } else if (res.saysRequestGone()) {
                // The server no longer has this request: it is not left to hold back the ones queued
                // after it (`INV-2898`). It was not sent, so it is not counted as flushed.
                offline.acknowledgeOutboundAction(pending.clientMessageId)
            } else {
                return DecisionReplay(flushed, transient(res.statusCode))
            }
        }
        return DecisionReplay(flushed)
    }

    /**
     * Whether the server says it no longer has the request: `404 api-not-found`, the contract's whole
     * 404 here. Nothing else is taken for it — a 404 that says something else may come from something
     * in front of the server, and the request may well still be there.
     */
    private fun TransportResponse.saysRequestGone(): Boolean =
        statusCode == 404 && ApiErrorEnvelope.inBody(body)?.code == "api-not-found"

    suspend fun allowOnce(items: List<InboxDecisionItem.ToolApproval>): com.lumenopen.lumenbox.generated.models.InboxAllowResult {
        check(approvals.start(items))
        try {
            val offline = openDecisionStore()
            return offline.decisionOutboxMutex.withLock {
                val pending = offline.pendingOutboundActions().mapNotNull { it.inboxItemId }.toSet()
                check(items.none { it.id in pending || offline.approvalResult(it.id) != null })
                workspace.allowOnce(items)
            }
        } finally {
            approvals.finish(items.map { it.id }.toSet())
        }
    }

    val workspace = WorkspaceActions(
        transportProvider, ::decisionHeaders,
        resumeProof = { id -> proofFor(null, id, "resume", StepUpChallenge.DEFAULT_DETAIL) },
        removeAllowed = { ids ->
            val offline = openDecisionStore()
            ids.forEach { recordApproval(offline, it, ApprovalStatus.ALLOWED) }
            removeItemsFromCache(ids)
        },
    )

    private suspend fun proofFor(
        item: InboxDecisionItem?,
        itemId: String,
        decision: String,
        detail: String,
    ): com.lumenopen.lumenbox.generated.models.StepUpProof {
        val authenticator = stepUpAuthenticator
            ?: throw StepUpAuthenticationException(StepUpProblem.AUTHENTICATOR_UNAVAILABLE)
        val deviceId = deviceIdProvider()
            ?: runCatching { store.openOfflineStore(connectionId).getText(ORG_META_TABLE, DEVICE_ID_ROW) }.getOrNull()
            ?: throw StepUpAuthenticationException(StepUpProblem.DEVICE_CREDENTIAL_ID_MISSING)
        val proof = authenticator.authenticateAndSign(
            StepUpChallenge(deviceId = deviceId, itemId = itemId, decision = decision, detail = detail),
            item,
        )
        if (proof.keyId.isBlank() || proof.signatureBase64Url.isBlank()) {
            throw StepUpAuthenticationException(StepUpProblem.EMPTY_PROOF)
        }
        return proof.toWire()
    }

    private suspend fun submitDurableAction(
        itemIdToRemove: String,
        kind: String,
        path: String,
        payloadJson: String,
    ): Boolean {
        val offline = openDecisionStore()
        return offline.decisionOutboxMutex.withLock {
            if (kind == "tool_approval" && (offline.approvalResult(itemIdToRemove) != null ||
                    offline.pendingOutboundActions().any { it.inboxItemId == itemIdToRemove })) return@withLock false
            try {
                sendDurableAction(offline, itemIdToRemove, kind, path, payloadJson)
            } finally {
                if (kind == "tool_approval" && offline.approvalResult(itemIdToRemove) == null &&
                    offline.pendingOutboundActions().any { it.inboxItemId == itemIdToRemove }
                ) {
                    approvals.settle(itemIdToRemove, ApprovalStatus.WAITING)
                }
            }
        }
    }

    private suspend fun sendDurableAction(
        offline: ConnectionOfflineStore,
        itemIdToRemove: String,
        kind: String,
        path: String,
        payloadJson: String,
    ): Boolean {
        val idempotencyKey = UUID.randomUUID().toString()
        val clientMessageId = "dec_${UUID.randomUUID()}"
        offline.enqueueOutboundAction(
            OutboundActionDraft(
                idempotencyKey = idempotencyKey,
                clientMessageId = clientMessageId,
                kind = kind,
                path = path,
                payloadJson = payloadJson,
                enqueuedAtEpochMillis = clockEpochSeconds() * 1_000L,
                organisationSessionId = organisationSessionId,
                inboxItemId = itemIdToRemove.takeIf { (organisationSessionId != null || kind == "tool_approval") && it.isNotBlank() },
            )
        )

        val transport = transportProvider()
        if (transport == null) {
            removeItemFromCache(itemIdToRemove)
            return false
        }

        val res = try {
            transport.send(
                TransportRequest(
                    method = "POST",
                    path = path,
                    headers = decisionHeaders(),
                    body = payloadJson.toByteArray(StandardCharsets.UTF_8),
                    idempotencyKey = idempotencyKey,
                )
            )
        } catch (err: IOException) {
            val networkInterrupted = err is SocketException || err is SocketTimeoutException ||
                err is UnknownHostException || err is EOFException ||
                (err is SSLHandshakeException && err.cause is EOFException)
            if (organisationSessionId != null && networkInterrupted) throw InboxDecisionQueuedException(clientMessageId, err)
            throw err
        }
        // A decision the server refuses (`decision-refused`) is refused for good: it is not left to be
        // sent again, and the server's own sentence comes back whole, to be shown as it is (INV-2762).
        val refusal = if (res.statusCode == 409) ApiErrorEnvelope.inBody(res.body)?.takeIf { it.code == "decision-refused" } else null
        if (refusal != null) {
            offline.acknowledgeOutboundAction(clientMessageId)
            throw WorkDecisionRefusedException(refusal.error, res.statusCode)
        }
        // The server no longer has this request: the action is not left to be sent again, and its
        // card not left as something to be decided again (`INV-2898`). The server's error still comes back.
        if (res.saysRequestGone()) {
            if (kind == "tool_approval") recordApproval(offline, itemIdToRemove, ApprovalStatus.UNKNOWN)
            keepingTheRefusal(res.statusCode, res.body) {
                offline.acknowledgeOutboundAction(clientMessageId)
                removeItemFromCache(itemIdToRemove)
            }
        }
        if (kind == "tool_approval" && ApiErrorEnvelope.inBody(res.body)?.isAccessRemoved == true) {
            approvals.clear()
            throwIfError(res.statusCode, res.body)
        }
        if (kind == "tool_approval" && res.statusCode in 400..499 && res.statusCode !in setOf(408, 425, 429)) {
            offline.acknowledgeOutboundAction(clientMessageId)
        }
        throwIfError(res.statusCode, res.body)
        if (kind == "tool_approval") recordAck(offline, itemIdToRemove, path, res.body)
        offline.acknowledgeOutboundAction(clientMessageId)
        removeItemFromCache(itemIdToRemove)
        return true
    }

    private fun removeItemFromCache(itemId: String) = removeItemsFromCache(setOf(itemId))

    private fun removeItemsFromCache(ids: Set<String>) {
        val offline = runCatching { openDecisionStore() }.getOrNull() ?: return
        val remaining = InboxCache.removeAll(offline, ids)
        store.updateNeedsYouCount(connectionId, remaining.size)
    }

    private fun decisionHeaders(): Map<String, String> = buildMap {
        put("Content-Type", "application/json")
        put("Accept", "application/json")
        decisionLanguageTag()?.takeIf { it.isNotBlank() }?.let { put("Accept-Language", it) }
    }

    /**
     * Takes out a card the server says is gone. Should the cache refuse — it cannot be written just
     * then — the server's refusal is still what the caller gets, with the cache's own failure on it:
     * a failure of this phone's storage does not stand in for the server's word. The card stays
     * until the next refresh reads the server again.
     */
    private fun takeCardOutKeepingTheRefusal(itemId: String, statusCode: Int, body: ByteArray) =
        keepingTheRefusal(statusCode, body) { removeItemFromCache(itemId) }

    /**
     * [cleanup] is what this phone does with a card the server says is gone. Should the storage
     * refuse it, the server's refusal is still what the caller gets, the storage's own failure kept
     * on it; what could not be done is done by the next flush, or by the next refresh.
     */
    private inline fun keepingTheRefusal(statusCode: Int, body: ByteArray, cleanup: () -> Unit) {
        try {
            cleanup()
        } catch (cleanupFailure: Exception) {
            try {
                throwIfError(statusCode, body)
            } catch (refusal: ApiEnvelopeException) {
                refusal.addSuppressed(cleanupFailure)
                throw refusal
            }
            throw cleanupFailure
        }
    }

    private fun <T> encode(serializer: kotlinx.serialization.KSerializer<T>, value: T): String =
        LumenBoxJson.default.encodeToString(serializer, value)

    private fun <T> decode(serializer: kotlinx.serialization.KSerializer<T>, body: ByteArray): T =
        LumenBoxJson.default.decodeFromString(serializer, body.toString(StandardCharsets.UTF_8))

    private fun urlEncode(value: String): String =
        java.net.URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun urlEncodePath(segment: String): String =
        java.net.URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun throwIfError(statusCode: Int, body: ByteArray) {
        if (statusCode in 200..299) return
        ApiErrorEnvelope.inBody(body)?.let { throw ApiEnvelopeException(statusCode, it) }
        throw IllegalStateException("Inbox operation failed with HTTP $statusCode")
    }
}
