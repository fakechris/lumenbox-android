package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.HttpStatusException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.generated.models.Agent
import com.lumenopen.lumenbox.generated.models.Board
import com.lumenopen.lumenbox.generated.models.CardAction
import com.lumenopen.lumenbox.generated.models.SidechatLink
import com.lumenopen.lumenbox.generated.models.StartSidechat
import com.lumenopen.lumenbox.generated.models.ChangeRecord
import com.lumenopen.lumenbox.generated.models.Changes
import com.lumenopen.lumenbox.generated.models.ConversationEvent
import com.lumenopen.lumenbox.generated.models.ConversationPage
import com.lumenopen.lumenbox.generated.models.Attachment
import com.lumenopen.lumenbox.generated.models.Deliverable
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.generated.models.MessagePage
import com.lumenopen.lumenbox.generated.models.MessageSent
import com.lumenopen.lumenbox.generated.models.SendMessage
import com.lumenopen.lumenbox.generated.models.Upload
import com.lumenopen.lumenbox.generated.models.Work
import com.lumenopen.lumenbox.generated.models.WorkChange
import com.lumenopen.lumenbox.generated.models.WorkChangePage
import com.lumenopen.lumenbox.generated.models.WorkPage
import com.lumenopen.lumenbox.generated.models.WorkPageCounts
import com.lumenopen.lumenbox.inbox.InboxCache
import com.lumenopen.lumenbox.relay.StreamTarget
import com.lumenopen.lumenbox.storage.ConnectionOfflineStore
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.OutboundActionDraft
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.SendTrace
import com.lumenopen.lumenbox.transport.TransportRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.EOFException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

@Serializable
private data class StagedUploadSpec(
    val localId: String,
    val fileName: String,
    val mimeType: String,
    val kind: String,
    val sizeBytes: Long,
    val uploadIdempotencyKey: String,
    val uploadedAttachmentId: String? = null,
)

@Serializable
private data class StagedPromptBundle(
    val clientMessageId: String,
    val sendIdempotencyKey: String,
    val conversationId: String,
    val text: String,
    val createdAt: String,
    val uploads: List<StagedUploadSpec> = emptyList(),
    val uploadProblem: PendingUploadProblem? = null,
    val messagePostAttempted: Boolean? = null,
    val sendClientMessageId: String? = null,
    val firstPostAt: String? = null,
    val refusalReason: String? = null,
    val trace: SendTrace? = null,
) {
    // Older drafts with every attachment uploaded may already have posted.
    val mayHavePosted get() = messagePostAttempted ?: uploads.all { it.uploadedAttachmentId != null }

    fun delivery(): PendingMessageDelivery = when (val problem = uploadProblem) {
        PendingUploadProblem.DELIVERY_UNCONFIRMED -> if (refusalReason != null) {
            PendingMessageDelivery.Failed(PendingUploadProblem.REFUSED, refusalReason)
        } else {
            PendingMessageDelivery.Unconfirmed
        }
        null -> if (mayHavePosted) PendingMessageDelivery.Unconfirmed else PendingMessageDelivery.Queued
        else -> PendingMessageDelivery.Failed(problem, refusalReason)
    }

    fun sentId(personId: String): String {
        // Host v1 chat.once: the identity on the transcript, not its (possibly grouped) row id.
        val identity = "message\n$personId\n$conversationId\n${sendClientMessageId ?: clientMessageId}"
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
        return "v1-" + digest.take(20).joinToString("") { "%02x".format(it) }
    }

    fun accepted(id: String, at: String) = pendingMessage().copy(
        id = id,
        createdAt = at,
        pendingSend = false,
        pendingDelivery = null,
        attachments = uploads.map {
            AttachmentSummary(it.uploadedAttachmentId ?: it.localId, it.fileName, it.mimeType, it.kind, it.sizeBytes)
        },
    )

    fun pendingMessage() = CommittedMessage(
        id = "pending:$clientMessageId",
        conversationId = conversationId,
        clientMessageId = clientMessageId,
        role = messageRoleFor("person"),
        text = text,
        createdAt = createdAt,
        attachments = uploads.map {
            AttachmentSummary("local:${it.localId}", it.fileName, it.mimeType, it.kind, it.sizeBytes)
        },
        pendingSend = true,
        kind = "person",
        pendingDelivery = delivery(),
    )
}

internal const val LEGACY_CONVERSATION_PREFIX = "local_conv_"

/**
 * Why a conversation, board or deliverable step failed, as a kind (`INV-2764`): the words a person
 * reads the app supplies from its resources.
 */
enum class ConversationBoardProblem {
    /** A message is already waiting to be sent under the id given for another one: it is not written over. */
    MESSAGE_ALREADY_WAITING,

    /** A message was sent with neither text nor attachments. */
    MESSAGE_EMPTY,

    /** Offline: the stop command was not sent, so the turn goes on as it was. */
    STOP_NOT_SENT_OFFLINE,

    /** Offline: a deliverable's preview needs a short-lived signed link, and none can be asked for. */
    PREVIEW_LINK_OFFLINE,

    /** The deliverable is no longer on the server. */
    DELIVERABLE_MISSING,

    /** Offline: the deliverable's bytes were not downloaded. */
    DELIVERABLE_DOWNLOAD_OFFLINE,

    /** The deliverable's signed link has expired; a fresh one is needed. */
    DELIVERABLE_LINK_EXPIRED,
}

/**
 * What one read of the conversation list came to (`INV-2760`): what is kept of the list, and
 * whether that is the whole of it.
 */
data class ConversationListRead(
    val conversations: List<ConversationSummary>,
    /** The page read was the list's last one: no conversation of this installation is outside what was kept. */
    val complete: Boolean,
)

/** How the lookup of agents' `main` conversations ended (`INV-2760`). */
data class MainConversations(
    /** For each agent whose `main` conversation was found: it. */
    val main: Map<String, ConversationSummary>,
    /**
     * The agents the lookup could not finish for: a read the installation did not answer, or
     * pages that ran out. Such an agent may well have a conversation; the roster must not offer
     * to start one until the lookup has been made to its end.
     */
    val unresolved: Set<String>,
)

/** What one read of the work list came to (`INV-2762`): what was read, and whether that is the whole of what was asked for. */
data class WorkListRead(
    val items: List<WorkItemSummary>,
    val complete: Boolean,
    val counts: WorkPageCounts? = null,
)

/** What was made for one top-level piece of work, and whether the whole of it was read (`INV-2762`). */
data class WorkUnderRead(
    val items: List<WorkItemSummary>,
    val complete: Boolean,
)

/** A task's history, oldest first, and whether its last change was read (`INV-2762`). */
data class WorkHistoryRead(
    val changes: List<WorkChange>,
    val complete: Boolean,
)

/** Carries [reason] and nothing else a person reads; `message` stays short English for logs and tests. */
class ConversationBoardException(
    val reason: ConversationBoardProblem,
) : IllegalStateException("conversation-board: ${reason.name}")

/** What a frame of a conversation's live stream left the app to do once it is handled. */
enum class ConversationStreamEffect {
    NONE,

    /** A message was kept: what the conversation holds is read again from `/messages`. */
    MESSAGES_CHANGED,

    /** The turn is over: the words shown live are replaced by the record's. */
    TURN_ENDED,
}

/**
 * Conversations and their messages, work and the board, deliverables, and the inbox snapshot
 * (`docs/106 §4.2`, `docs/110 §2`), kept in the installation's encrypted store and brought up to
 * date from the server's change ledger.
 *
 * The ledger says *what* changed, never the thing itself (`GET /changes?since=`, `GET /events`):
 * each record is followed to its content — `GET /work/{id}`, `/conversations/{id}/messages`,
 * `/inbox`, `/deliverables/{id}` — and only once every record of a page is dealt with is the
 * watermark (`durableSeq`) moved. A `reset` means too much was missed to be told change by change:
 * everything is read again. Works identically across Personal Mac (`EncryptedRelayTransport.overMux`
 * + `RelayMux.openStream`) and Organisation (`DirectHttpsTransport` + HTTPS SSE) installations.
 */
class ConversationAndBoardCoordinator(
    private val connectionId: String,
    private val store: InstallationStore,
    private val transportProvider: () -> ApiTransport?,
    private val sseConnectorProvider: () -> LiveSseConnector? = { null },
    private val clock: () -> Instant = { Instant.now() },
    private val linkExpirySafetySkewSeconds: Long = 15L,
    /** The server's origin, for what the contract gives as a path on this server; null when not known here. */
    private val serverOriginProvider: () -> String? = { null },
    private val languageTag: () -> String = { java.util.Locale.getDefault().toLanguageTag() },
) {
    companion object {
        // Leave a minute for transit before the host expires both replay keys.
        private const val SAFE_REPLAY_SECONDS = 24 * 60 * 60L - 60
        private const val CONVERSATIONS_TABLE = "conversationsSnapshot"
        private const val CONVERSATIONS_ROW = "items"
        private const val MESSAGES_TABLE = "conversationMessages"
        private const val WORK_TABLE = "workSnapshot"
        private const val WORK_ROW = "items"
        private const val BOARD_TABLE = "boardSnapshot"
        private const val BOARD_ROW = "projection"
        private const val DELIVERABLES_TABLE = "deliverablesSnapshot"
        private const val DELIVERABLES_ROW = "items"
        private const val EVENTS_META_TABLE = "eventsCursor"
        private const val LAST_EVENT_ID_ROW = "lastEventId"
        internal const val STAGED_BUNDLES_TABLE = "stagedPromptBundles"
        private const val STAGED_BLOBS_TABLE = "stagedUploadBlobs"
        private const val MAX_CHANGES_PAGES_PER_SYNC = 32
        private const val STREAM_RECONNECT_BASE_DELAY_MILLIS = 1_000L
        private const val STREAM_RECONNECT_MAX_DELAY_MILLIS = 30_000L
        private const val STREAM_RECONNECT_MAX_EXPONENT = 5

        /** Past this many changed work items, read the work list again. */
        private const val MAX_INDIVIDUAL_WORK_READS = 25
        private const val INBOX_PAGE = 100

        private fun streamReconnectDelayMillis(attempt: Int): Long {
            var delayMillis = STREAM_RECONNECT_BASE_DELAY_MILLIS
            repeat(attempt.coerceAtMost(STREAM_RECONNECT_MAX_EXPONENT)) {
                delayMillis = (delayMillis * 2).coerceAtMost(STREAM_RECONNECT_MAX_DELAY_MILLIS)
            }
            return delayMillis
        }

        private fun isRetryableHttpStatus(statusCode: Int): Boolean =
            statusCode == 408 || statusCode == 429 || statusCode in 500..599

        // Android reports a socket closed before the TLS handshake finishes this way.
        private fun SSLException.isEarlyHandshakeEof(): Boolean =
            this is SSLHandshakeException && cause is EOFException

        internal fun migrateLegacyPendingMessages(
            offline: ConnectionOfflineStore,
            localId: String,
            serverId: String,
        ): List<CommittedMessage> = offline.rowKeys(STAGED_BUNDLES_TABLE).mapNotNull { key ->
            val bundle = offline.getJson(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer())
                ?.takeIf { it.conversationId == localId || it.conversationId == serverId }
                ?: return@mapNotNull null
            if (bundle.conversationId == serverId) return@mapNotNull bundle.pendingMessage()
            val migrated = bundle.copy(conversationId = serverId)
            if (!offline.putJsonIfPresent(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer(), migrated)) {
                return@mapNotNull null
            }
            migrated.pendingMessage()
        }

        internal fun discardLegacyPendingMessages(offline: ConnectionOfflineStore, localId: String) {
            for (key in offline.rowKeys(STAGED_BUNDLES_TABLE)) {
                val bundle = offline.getJson(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer())
                    ?.takeIf { it.conversationId == localId } ?: continue
                offline.deleteRow(STAGED_BUNDLES_TABLE, key)
                bundle.uploads.forEach { offline.deleteRow(STAGED_BLOBS_TABLE, "${key}_${it.localId}") }
            }
        }

        /**
         * Takes back what was put in for a message whose putting in did not go all the way
         * (`INV-2276`): its record, its files, and its line in the conversation's cache. The record
         * is written last, and the store puts a row in only once its table is written out, so where
         * the putting in stopped there is none for the worker — which sends by it — to find; it is
         * taken out all the same. Nothing else the conversation has there is touched.
         */
        internal fun takeBackStaged(offline: ConnectionOfflineStore, conversationId: String, clientMessageId: String, localIds: List<String>) {
            // Best effort, on a phone that is already refusing: what cannot be written out does not
            // hide what went wrong. What the store holds in memory is changed before that, all the same.
            runCatching { offline.deleteRow(STAGED_BUNDLES_TABLE, clientMessageId) }
            runCatching {
                offline.updateJson(MESSAGES_TABLE, conversationId, ListSerializer(CommittedMessage.serializer())) { cached ->
                    cached.orEmpty().filterNot { it.pendingSend && it.clientMessageId == clientMessageId }
                }
            }
            localIds.forEach { runCatching { offline.deleteRow(STAGED_BLOBS_TABLE, "${clientMessageId}_$it") } }
        }
    }

    private val previewCache = ConcurrentHashMap<String, DeliverablePreviewTicket>()

    private suspend inline fun <T> withOutboxLock(action: (ConnectionOfflineStore) -> T): T {
        val offline = store.openOfflineStore(connectionId)
        return offline.conversationOutboxMutex.withLock { action(offline) }
    }

    private val _liveTurns = MutableStateFlow<Map<String, LiveTurnDraft>>(emptyMap())
    val liveTurns: StateFlow<Map<String, LiveTurnDraft>> = _liveTurns.asStateFlow()

    /**
     * Moves whenever what is kept of the work changes — a durable change record followed to its
     * work, a read of one piece of work, a refresh. A change of work alone moves no conversation,
     * so this is what a screen showing work watches to know its copy is old.
     */
    private val _acceptedCardActions = MutableStateFlow<Set<String>>(emptySet())
    val acceptedCardActions = _acceptedCardActions.asStateFlow()

    // Unlike workRevision, detail reads themselves must never invalidate an open detail.
    private val _remoteWorkRevision = MutableStateFlow(0)
    val remoteWorkRevision = _remoteWorkRevision.asStateFlow()

    private val _workRevision = MutableStateFlow(0)
    val workRevision: StateFlow<Int> = _workRevision.asStateFlow()
    private data class LiveTurnTextReconciliation(
        var turnId: String,
        val baselineAgentMessageIds: Set<String>,
        /** Each record the words it held when it was last applied: unchanged, it is not applied again. */
        val appliedRecordTexts: MutableMap<String, String> = mutableMapOf(),
        var streamedResponseText: String = "",
        var persistedResponseText: String = "",
        /** Counted once per text delta from the stream: what reconciliation trims is not stream progress. */
        var streamRevision: Long = 0,
        /**
         * Where the newest record stood when the draft began, in the server's own order
         * (`INV-2766`). The stream carries no time, and the phone's clock is not the server's:
         * order is what tells this turn's records from an earlier turn's late one.
         */
        val baselineEdge: MessageOrder?,
    )

    /** A record's place in the server's order: parsed instant first (ISO strings vary in fractional width), then id. */
    private data class MessageOrder(val instant: Instant, val id: String) : Comparable<MessageOrder> {
        override fun compareTo(other: MessageOrder): Int =
            compareBy<MessageOrder>({ it.instant }, { it.id }).compare(this, other)
    }
    private val liveTurnTextReconciliations = mutableMapOf<String, LiveTurnTextReconciliation>()
    private sealed interface TurnEventState {
        object Idle : TurnEventState
        data class Active(val turnId: String?, val identity: Any = Any()) : TurnEventState {
            fun matches(previous: Active?): Boolean =
                previous != null && (identity === previous.identity || (turnId != null && turnId == previous.turnId))
        }
    }
    private val turnEventStates = MutableStateFlow<Map<String, TurnEventState>>(emptyMap())

    /** The stream's current answer, independent of draft text and older directory reads; null before it speaks. */
    fun observeTurnRunning(conversationId: String): Flow<Boolean?> = turnEventStates
        .map { states -> states[conversationId]?.let { it != TurnEventState.Idle } }
        .distinctUntilChanged()

    private fun recordTurnState(conversationId: String, state: TurnEventState) {
        turnEventStates.update { it + (conversationId to state) }
    }

    // ---- Local Encrypted Cache Readers ----

    fun readCachedConversations(): List<ConversationSummary> =
        openStoreOrNull()?.getJson(CONVERSATIONS_TABLE, CONVERSATIONS_ROW, ListSerializer(ConversationSummary.serializer())).orEmpty()

    fun readCachedMessages(conversationId: String): List<CommittedMessage> {
        val offline = openStoreOrNull() ?: return emptyList()
        val cached = offline.getJson(MESSAGES_TABLE, conversationId, ListSerializer(CommittedMessage.serializer())).orEmpty()
        return withPendingDelivery(offline, cached)
    }

    private fun withPendingDelivery(
        offline: ConnectionOfflineStore,
        messages: List<CommittedMessage>,
    ): List<CommittedMessage> = messages.map { message ->
        val key = message.clientMessageId
        if (!message.pendingSend || key == null) message else message.copy(
            pendingDelivery = offline.getJson(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer())?.delivery(),
        )
    }

    fun isLegacyConversationPending(conversationId: String): Boolean =
        conversationId.startsWith(LEGACY_CONVERSATION_PREFIX) && readCachedConversations().any { it.id == conversationId }

    fun readCachedWorkItems(): List<WorkItemSummary> =
        openStoreOrNull()?.getJson(WORK_TABLE, WORK_ROW, ListSerializer(WorkItemSummary.serializer())).orEmpty()

    fun readCachedBoard(): BoardSnapshot =
        openStoreOrNull()?.getJson(BOARD_TABLE, BOARD_ROW, BoardSnapshot.serializer()) ?: BoardSnapshot()

    fun readCachedDeliverables(): List<DeliverableMetadata> =
        openStoreOrNull()?.getJson(DELIVERABLES_TABLE, DELIVERABLES_ROW, ListSerializer(DeliverableMetadata.serializer())).orEmpty()

    fun readCachedInboxItems(): List<InboxDecisionItem> =
        openStoreOrNull()?.let { InboxCache.views(it) }.orEmpty()

    fun currentDurableSeq(): Long = openStoreOrNull()?.durableSeq() ?: 0L

    fun pendingPromptCount(): Int = openStoreOrNull()?.rowKeys(STAGED_BUNDLES_TABLE)?.size ?: 0

    fun hasAutomaticallyRetriablePrompts(): Boolean {
        val offline = openStoreOrNull() ?: return false
        return stagedPromptsInOrder(offline).distinctBy { it.conversationId }.any { it.uploadProblem == null }
    }

    /** Whether a card's action waits in the outbox to be sent. */
    fun hasQueuedCardActions(): Boolean =
        openStoreOrNull()?.pendingOutboundActions()?.any { it.kind == "conversation_card_action" } == true

    private fun stagedPromptsInOrder(offline: ConnectionOfflineStore): List<StagedPromptBundle> =
        offline.rowKeys(STAGED_BUNDLES_TABLE)
            .mapNotNull { key -> offline.getJson(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer()) }
            .sortedBy { Instant.parse(it.createdAt) }

    fun refusedAttachments(conversationId: String, clientMessageId: String): List<LocalUploadAttachment>? {
        val offline = openStoreOrNull() ?: return null
        val draft = offline.getJson(STAGED_BUNDLES_TABLE, clientMessageId, StagedPromptBundle.serializer()) ?: return null
        if (draft.conversationId != conversationId || draft.delivery() !is PendingMessageDelivery.Failed) return null
        return draft.uploads.map {
            val bytes = offline.get(STAGED_BLOBS_TABLE, "${clientMessageId}_${it.localId}") ?: return null
            LocalUploadAttachment(it.localId, it.fileName, it.mimeType, AttachmentMediaKind.infer(it.kind, it.mimeType), bytes)
        }
    }

    suspend fun deleteUndeliveredMessage(conversationId: String, clientMessageId: String) {
        val offline = store.openOfflineStore(connectionId)
        offline.discardWhenNotSubmitting(clientMessageId) {
            removeUndeliveredMessage(offline, conversationId, clientMessageId)
            store.onDelivery(clientMessageId, false)
        }
    }

    private fun removeUndeliveredMessage(offline: ConnectionOfflineStore, conversationId: String, clientMessageId: String) {
        val bundle = offline.getJson(STAGED_BUNDLES_TABLE, clientMessageId, StagedPromptBundle.serializer())
            ?: return
        if (bundle.conversationId != conversationId) return
        offline.deleteRow(STAGED_BUNDLES_TABLE, clientMessageId)
        offline.updateJson(MESSAGES_TABLE, conversationId, ListSerializer(CommittedMessage.serializer())) { cached ->
            cached.orEmpty().filterNot { it.pendingSend && it.clientMessageId == clientMessageId }
        }
        bundle.uploads.forEach { offline.deleteRow(STAGED_BLOBS_TABLE, "${clientMessageId}_${it.localId}") }
    }

    // ---- 1. Durable Ledger Catch-Up (`GET /api/v1/changes?since=<durableSeq>`) ----

    /**
     * Brings the local store up to date on app launch, foreground resume, or wake (`docs/110 §2`).
     * Loops while `hasMore`. Each page's records are followed to their content first; the watermark
     * moves to the page's `durableSeq` only when they all are, so a page that fails is asked for again.
     */
    suspend fun syncDurableChanges(): Long {
        val transport = transportProvider() ?: return currentDurableSeq()
        val offline = store.openOfflineStore(connectionId)
        var cursor = offline.durableSeq() ?: 0L
        var pages = 0

        while (pages < MAX_CHANGES_PAGES_PER_SYNC) {
            pages += 1
            val res = transport.send(
                TransportRequest(method = "GET", path = "/api/v1/changes?since=$cursor", headers = mapOf("Accept" to "application/json"))
            )
            throwIfError(res.statusCode, res.body)
            val changes = decode(Changes.serializer(), res.body)

            if (changes.reset) {
                // Too far behind to be told change by change: read everything again, then go on from here.
                reloadEverything(offline, transport)
            } else {
                applyChangeRecords(offline, transport, changes.items)
            }

            val next = changes.durableSeq
            offline.advanceDurableSeq(next)
            val progressed = next > cursor
            cursor = next
            if (!changes.hasMore || !progressed) break
        }
        return offline.durableSeq() ?: cursor
    }

    /**
     * Follows each change record to what it names (`ChangeRecord`): the work, the deliverable, the
     * conversations and their messages are read again, the inbox is read again when anything in it
     * changed, and what is gone is removed. A thing the server no longer has is removed too.
     */
    private suspend fun applyChangeRecords(offline: ConnectionOfflineStore, transport: ApiTransport, records: List<ChangeRecord>) {
        val (gone, changed) = records.partition { it.op == "delete" }
        val conversationsGone = gone.filter { it.type == "conversation" }.map { it.id }.toSet()
        val workGone = gone.filter { it.type == "work" }.map { it.id }.toSet()
        val workChanged = changed.filter { it.type == "work" }.map { it.id }.toSet()
        val inboxChanged = records.any { it.type == "inbox" }

        // A conversation is new, or something was sent in it; a message names the conversation it is in.
        val conversationsChanged = changed.filter { it.type == "conversation" }.map { it.id }.toSet() +
            changed.filter { it.type == "message" }.mapNotNull { it.conversationId }.toSet()

        conversationsGone.forEach { removeConversation(offline, it) }
        workGone.forEach { removeWork(offline, it) }

        if (workChanged.size > MAX_INDIVIDUAL_WORK_READS) {
            refreshWorkItems()
        } else {
            for (id in workChanged) upsertWork(offline, transport, id)
        }
        applyDeliverableChanges(offline, transport, records)
        val changedWork = workChanged + workGone
        if (inboxChanged || changedWork.isNotEmpty()) {
            _remoteWorkRevision.value += 1
            if (inboxChanged || readCachedInboxItems().any { it.workId in changedWork }) {
                refreshInboxSnapshot(offline, transport)
            }
        }

        if (conversationsChanged.isNotEmpty() || conversationsGone.isNotEmpty()) {
            refreshConversations()
            for (id in conversationsChanged) {
                refreshConversationMessages(id)
            }
        }
        // Agents (`type: agent`) are read where they are listed; their `status` is not a change.
    }

    /** Everything this coordinator keeps, read again: after a `reset`, or a first sync with nothing kept. */
    suspend fun reloadEverything() {
        val transport = transportProvider() ?: return
        reloadEverything(store.openOfflineStore(connectionId), transport)
    }

    private suspend fun reloadEverything(offline: ConnectionOfflineStore, transport: ApiTransport) {
        refreshBoard()
        refreshWorkItems()
        _remoteWorkRevision.value += 1
        refreshConversations()
        refreshInboxSnapshot(offline, transport)
        // The open conversation's messages are read when it is opened.
    }

    private suspend fun upsertWork(offline: ConnectionOfflineStore, transport: ApiTransport, workId: String) {
        val work = fetch(transport, "/api/v1/work/${urlEncodePath(workId)}", Work.serializer()) ?: run {
            removeWork(offline, workId)
            return
        }
        putWorkItems(offline, readCachedWorkItems().filterNot { it.id == workId } + work.toDomain())
    }

    private fun removeWork(offline: ConnectionOfflineStore, workId: String) {
        putWorkItems(offline, readCachedWorkItems().filterNot { it.id == workId })
    }

    private fun putWorkItems(offline: ConnectionOfflineStore, items: List<WorkItemSummary>) {
        val sorted = items.sortedByDescending { it.updatedAt }
        offline.putJson(WORK_TABLE, WORK_ROW, ListSerializer(WorkItemSummary.serializer()), sorted)
        _workRevision.value += 1
    }

    /** Work summaries do not contain the deliverables. Fetch once per id and commit the page in one write. */
    private suspend fun applyDeliverableChanges(
        offline: ConnectionOfflineStore, transport: ApiTransport, records: List<ChangeRecord>,
    ) {
        val latest = records.filter { it.type == "deliverable" }.associateBy { it.id }
        if (latest.isEmpty()) return
        val replacements = latest.values.mapNotNull { record ->
            if (record.op == "delete") return@mapNotNull null
            val item = fetch(transport, "/api/v1/deliverables/${urlEncodePath(record.id)}", Deliverable.serializer())
                ?: return@mapNotNull null
            DeliverableMetadata(
                id = item.id,
                title = item.name,
                mimeType = item.mimeType,
                sizeBytes = item.sizeBytes,
                workId = item.workId,
                createdAt = item.at.isoInstant(),
            )
        }
        offline.updateJson(DELIVERABLES_TABLE, DELIVERABLES_ROW, ListSerializer(DeliverableMetadata.serializer())) { previous ->
            (previous.orEmpty().filterNot { it.id in latest } + replacements).sortedByDescending { it.createdAt }
        }
    }

    private fun removeConversation(offline: ConnectionOfflineStore, conversationId: String) {
        offline.putJson(
            CONVERSATIONS_TABLE,
            CONVERSATIONS_ROW,
            ListSerializer(ConversationSummary.serializer()),
            readCachedConversations().filterNot { it.id == conversationId }.sortedByDescending { it.updatedAt },
        )
        offline.deleteRow(MESSAGES_TABLE, conversationId)
        clearLiveTurn(conversationId)
    }

    /** `GET /api/v1/inbox`, first page: what the installation's `Needs you` count is made of. */
    suspend fun refreshInboxSnapshot(): List<InboxDecisionItem> {
        val transport = transportProvider() ?: return readCachedInboxItems()
        return refreshInboxSnapshot(store.openOfflineStore(connectionId), transport)
    }

    private suspend fun refreshInboxSnapshot(offline: ConnectionOfflineStore, transport: ApiTransport): List<InboxDecisionItem> {
        // Through `reading`: a card taken out of the cache while this was out is not put back (`INV-2584`).
        val items = InboxCache.reading(offline) {
            val path = "/api/v1/inbox?limit=$INBOX_PAGE"
            val first = fetch(transport, path, InboxPage.serializer()) ?: return@reading null
            InboxCache.allPages(first) { cursor ->
                fetch(transport, "$path&cursor=${urlEncode(cursor)}", InboxPage.serializer()) ?: throw java.io.IOException()
            }
        } ?: return readCachedInboxItems()
        store.updateNeedsYouCount(connectionId, items.size)
        return items.map { InboxDecisionItem.from(it) }
    }

    // ---- 2. Conversations & Committed Messages ----

    suspend fun refreshConversations(limit: Int = 50, cursor: String? = null, requireConnection: Boolean = false): List<ConversationSummary> =
        refreshConversationsPage(limit, cursor, requireConnection).conversations

    /**
     * [refreshConversations], and whether the page read was the list's last one (`INV-2760`). The
     * roster may conclude that a conversation is gone only from a list it read to its end; a page
     * that stopped short, or what is cached, says nothing. A later page read to its end makes the
     * kept list whole too, as the pages before it were read in turn.
     */
    suspend fun refreshConversationsPage(
        limit: Int = 50,
        cursor: String? = null,
        requireConnection: Boolean = false,
    ): ConversationListRead {
        val transport = transportProvider() ?: run {
            check(!requireConnection) { "Conversation transport disconnected" }
            return ConversationListRead(readCachedConversations(), complete = false)
        }
        val query = buildList {
            add("limit=${limit.coerceIn(1, 100)}")
            if (!cursor.isNullOrBlank()) add("cursor=${urlEncode(cursor)}")
        }.joinToString("&")
        val page = fetch(transport, "/api/v1/conversations?$query", ConversationPage.serializer())
            ?: return ConversationListRead(readCachedConversations(), complete = false)
        // The pages of one pass — the first, then each one its cursor names — are remembered
        // while they are read. The pass's last page then knows the whole of what the pass read,
        // and the list becomes exactly that: a conversation the pass did not see is gone, even
        // one kept from a read before it.
        val whole = page.nextCursor.isNullOrBlank()
        val ids = page.items.map { it.id }
        val pagesRead = if (cursor.isNullOrBlank()) {
            PagesRead().also { it.ids += ids }
        } else {
            pagesReadThisPass[connectionId]?.takeIf { it.nextCursor == cursor }?.also { it.ids += ids }
        }
        if (pagesRead != null) {
            pagesRead.nextCursor = page.nextCursor
            pagesReadThisPass[connectionId] = pagesRead
        }
        // The newest page is the list as the installation holds it; what was kept of a page read
        // before it is dropped, except a legacy conversation, which the list does not carry —
        // unless more pages follow it: a list not read to its end cannot say a conversation it
        // does not show is gone, so what was kept stays (a conversation read on a later page, one
        // the roster asked for by name). A later page whose pass is no longer remembered (the
        // process started again in between) says only what it shows, and what was kept stays.
        val wholePass = whole && pagesRead != null
        val kept = keepConversations(
            page.items.map { it.toDomain() },
            keepWhatWasKept = !wholePass && (cursor != null || !whole),
            alsoKeeping = pagesRead?.ids ?: emptySet(),
        )
        if (whole) pagesReadThisPass.remove(connectionId)
        return ConversationListRead(kept, complete = whole)
    }

    /**
     * The `main` conversations of agents that a page of the list did not show (`INV-2760`). The
     * newest page holds the conversations that changed last; an agent whose own conversation
     * changed before the page's end is not on it, and the roster would offer to start a
     * conversation the agent already has. So each such agent's conversations are read, newest
     * first, until its `main` one is there or its list ends; what is read is kept with the rest.
     * An agent whose list was read to its end without one has none. An agent the lookup could
     * not finish for — the installation did not answer, has no such API, or its pages ran
     * out — is [MainConversations.unresolved]:
     * it is neither, and the roster asks again before offering to start one.
     */
    suspend fun findMainConversations(agentIds: Collection<String>, limit: Int = 50, maxPages: Int = 5): MainConversations {
        val transport = transportProvider() ?: return MainConversations(emptyMap(), agentIds.toSet())
        val found = LinkedHashMap<String, ConversationSummary>()
        val unresolved = LinkedHashSet<String>()
        for (agentId in agentIds.distinct()) {
            var cursor: String? = null
            var pages = 0
            while (true) {
                pages += 1
                val query = buildList {
                    add("agentId=${urlEncode(agentId)}")
                    add("limit=${limit.coerceIn(1, 100)}")
                    if (!cursor.isNullOrBlank()) add("cursor=${urlEncode(cursor)}")
                }.joinToString("&")
                var page: ConversationPage? = null
                try {
                    page = fetch(transport, "/api/v1/conversations?$query", ConversationPage.serializer())
                } catch (err: CancellationException) {
                    throw err
                } catch (_: Exception) {
                    // The installation did not answer this one: not known either way.
                    unresolved += agentId
                    break
                }
                // The installation has no such API: nothing is known here either — not that
                // the agent has no conversation.
                if (page == null) {
                    unresolved += agentId
                    break
                }
                val items = page.items.map { it.toDomain() }
                keepConversations(items, keepWhatWasKept = true)
                val main = items.firstOrNull { it.kind == "main" }
                if (main != null) {
                    found[agentId] = main
                    break
                }
                cursor = page.nextCursor?.takeIf { it.isNotBlank() } ?: break
                if (pages >= maxPages) {
                    // The agent's list runs past as many pages as this phone will read.
                    unresolved += agentId
                    break
                }
            }
        }
        return MainConversations(found, unresolved)
    }

    /**
     * How many pieces of work are under way for each agent, for the roster (`INV-2760`): every
     * page of the list is followed, so an agent with more than a page is counted whole. `null`
     * when the number cannot stand — this phone holds no transport, the installation did not
     * answer, the list runs past [maxPages] — and the roster then says working without a number,
     * rather than a number it cannot stand behind. Work that is nobody's is not counted.
     */
    suspend fun countDoingByAgent(limit: Int = 50, maxPages: Int = 10): Map<String, Int>? {
        val transport = transportProvider() ?: return null
        val counts = HashMap<String, Int>()
        var cursor: String? = null
        var pages = 0
        while (true) {
            val query = buildList {
                add("state=doing")
                add("limit=${limit.coerceIn(1, 100)}")
                if (!cursor.isNullOrBlank()) add("cursor=${urlEncode(cursor)}")
            }.joinToString("&")
            val page = fetch(transport, "/api/v1/work?$query", WorkPage.serializer()) ?: return null
            for (item in page.items) item.agentId?.let { counts[it] = (counts[it] ?: 0) + 1 }
            cursor = page.nextCursor?.takeIf { it.isNotBlank() } ?: return counts
            pages += 1
            if (pages >= maxPages) return null
        }
    }

    /** The pages of one pass over the conversation list, while they are being read (`INV-2760`). */
    private class PagesRead {
        val ids: MutableSet<String> = LinkedHashSet()
        /** The cursor the pass's next page is read by; null once the pass's last page was read. */
        var nextCursor: String? = null
    }

    private val pagesReadThisPass = java.util.concurrent.ConcurrentHashMap<String, PagesRead>()

    /**
     * Keeps what was read of the list with what was kept before it, newest first (`INV-2760`);
     * what was kept is dropped, except a legacy conversation and one whose id is in
     * [alsoKeeping].
     */
    private suspend fun keepConversations(
        incoming: List<ConversationSummary>,
        keepWhatWasKept: Boolean,
        alsoKeeping: Set<String> = emptySet(),
    ): List<ConversationSummary> {
        val offline = store.openOfflineStore(connectionId)
        val mergedMap = readCachedConversations()
            .filter { keepWhatWasKept || it.id in alsoKeeping || it.id.startsWith(LEGACY_CONVERSATION_PREFIX) }
            .associateByTo(LinkedHashMap()) { it.id }
        for (item in incoming) mergedMap[item.id] = item
        val merged = mergedMap.values.sortedByDescending { it.updatedAt }
        offline.putJson(CONVERSATIONS_TABLE, CONVERSATIONS_ROW, ListSerializer(ConversationSummary.serializer()), merged)
        return merged
    }

    private suspend fun refreshConversationSummary(conversationId: String): ConversationSummary? {
        val transport = transportProvider() ?: return null
        var cursor: String? = null
        val seenCursors = mutableSetOf<String>()
        while (true) {
            val query = buildList {
                add("limit=100")
                if (!cursor.isNullOrBlank()) add("cursor=${urlEncode(cursor)}")
            }.joinToString("&")
            val page = try {
                fetch(transport, "/api/v1/conversations?$query", ConversationPage.serializer())
            } catch (err: ApiEnvelopeException) {
                if (err.statusCode == 404 && !err.envelope.isAccessRemoved) return null
                throw err
            } catch (err: HttpStatusException) {
                if (err.statusCode == 404) return null
                throw err
            } ?: return null
            val conversation = page.items.firstOrNull { it.id == conversationId }
            if (conversation != null) {
                val summary = conversation.toDomain()
                val offline = store.openOfflineStore(connectionId)
                val merged = (readCachedConversations().filterNot { it.id == conversationId } + summary)
                    .sortedByDescending { it.updatedAt }
                offline.putJson(CONVERSATIONS_TABLE, CONVERSATIONS_ROW, ListSerializer(ConversationSummary.serializer()), merged)
                return summary
            }
            val nextCursor = page.nextCursor?.takeIf { it.isNotBlank() } ?: break
            if (!seenCursors.add(nextCursor)) break
            cursor = nextCursor
        }
        return null
    }

    suspend fun refreshConversationMessages(
        conversationId: String,
        limit: Int = 100,
        cursor: String? = null,
        requireConnection: Boolean = false,
    ): List<CommittedMessage> {
        val transport = transportProvider() ?: run {
            check(!requireConnection) { "Conversation transport disconnected" }
            return readCachedMessages(conversationId)
        }
        val query = buildList {
            add("limit=${limit.coerceIn(1, 100)}")
            if (!cursor.isNullOrBlank()) add("cursor=${urlEncode(cursor)}")
        }.joinToString("&")
        val page = fetch(
            transport,
            "/api/v1/conversations/${urlEncodePath(conversationId)}/messages?$query",
            MessagePage.serializer(),
        ) ?: run {
            if (requireConnection) throw ConversationNotFoundException()
            return readCachedMessages(conversationId)
        }
        val offline = store.openOfflineStore(connectionId)
        val incoming = page.items.filter { it.conversationId == conversationId }.map { it.toDomain() }
        val pending = stagedPromptsInOrder(offline).filter { it.conversationId == conversationId && it.mayHavePosted }
        if (pending.isEmpty()) return mergeMessagesIntoCache(offline, conversationId, incoming)
        val personId = lookupPerson(transport) ?: return mergeMessagesIntoCache(offline, conversationId, incoming)
        val missing = pending.associateBy { it.sentId(personId) }.toMutableMap()
        val confirmed = mutableListOf<CommittedMessage>()
        fun checkReceipts(rows: List<CommittedMessage>) {
            for (row in rows) {
                if (row.kind != "person") continue
                for (id in row.sentIds) {
                    val draft = missing.remove(id) ?: continue
                    confirmed += draft.accepted(id, draft.createdAt)
                }
            }
        }
        checkReceipts(incoming + readCachedMessages(conversationId))
        val matches = mutableListOf<CommittedMessage>()
        val seen = mutableSetOf<String>()
        var next = page.nextCursor
        while (missing.isNotEmpty() && !next.isNullOrBlank() && seen.add(next)) {
            val older = fetch(
                transport,
                "/api/v1/conversations/${urlEncodePath(conversationId)}/messages?limit=100&cursor=${urlEncode(next)}",
                MessagePage.serializer(),
            ) ?: break
            val rows = older.items.filter { it.conversationId == conversationId && it.sentIds.orEmpty().any(missing::containsKey) }
                .map { it.toDomain() }
            matches += rows
            checkReceipts(rows)
            next = older.nextCursor
        }
        // Commit before retiring the outbox entry so a crash can only repeat the merge.
        val merged = mergeMessagesIntoCache(offline, conversationId, incoming + matches + confirmed)
        confirmed.forEach {
            val key = checkNotNull(it.clientMessageId)
            removeUndeliveredMessage(offline, conversationId, key)
            store.onDelivery(key, true)
        }
        return merged
    }

    private suspend fun lookupPerson(transport: ApiTransport): String? = try {
        fetch(transport, "/api/v1/me", kotlinx.serialization.json.JsonObject.serializer())
            ?.get("id")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
    } catch (err: Exception) {
        if (err is CancellationException || err is ApiEnvelopeException && err.envelope.isAccessRemoved) throw err
        null
    }

    // ---- 3. Foreground Live Streams (`/events` & `/conversations/{id}/stream`) ----

    /**
     * Collects the global event stream (`GET /api/v1/events`) with `Last-Event-ID` resume. Each
     * `change` event is one `ChangeRecord` (its `id` the record's `seq`), followed as in
     * [syncDurableChanges]; `ready` names the newest position once the replay is done; `reset` says
     * to read everything again. An event this client does not know changes nothing.
     */
    suspend fun collectGlobalEventsStream(
        onDurableEvent: (SseFrame) -> Unit = {},
    ) {
        val connector = sseConnectorProvider() ?: return
        val offline = store.openOfflineStore(connectionId)
        val lastEventId = offline.getText(EVENTS_META_TABLE, LAST_EVENT_ID_ROW)

        connector.openSseStream(
            target = StreamTarget.EVENTS,
            path = "/api/v1/events",
            lastEventId = lastEventId,
        ).collect { frame ->
            val transport = transportProvider() ?: throw java.io.IOException("event_transport_unavailable")
            handleGlobalEvent(offline, transport, frame)
            if (!frame.id.isNullOrBlank()) {
                offline.putText(EVENTS_META_TABLE, LAST_EVENT_ID_ROW, frame.id)
            }
            onDurableEvent(frame)
        }
    }

    suspend fun collectOrganisationGlobalEventsStreamWithRecovery(
        onDurableEvent: (SseFrame) -> Unit = {},
        onDurableCatchUp: suspend () -> Unit = {},
        onConversationDirectoryChanged: () -> Unit = {},
    ) {
        var retryAttempt = 0
        var catchUpBeforeReconnect = false
        var directorySnapshot = readCachedConversations()
        fun notifyDirectoryIfChanged() {
            val latest = readCachedConversations()
            if (latest != directorySnapshot) {
                directorySnapshot = latest
                onConversationDirectoryChanged()
            }
        }
        while (true) {
            var receivedFrame = false
            try {
                if (catchUpBeforeReconnect) {
                    syncDurableChanges()
                    notifyDirectoryIfChanged()
                    onDurableCatchUp()
                }
                collectGlobalEventsStream { frame ->
                    receivedFrame = true
                    onDurableEvent(frame)
                    notifyDirectoryIfChanged()
                }
            } catch (err: CancellationException) {
                throw err
            } catch (err: ApiEnvelopeException) {
                if (err.envelope.isAccessRemoved || !isRetryableHttpStatus(err.statusCode)) throw err
            } catch (err: HttpStatusException) {
                if (!isRetryableHttpStatus(err.statusCode)) throw err
            } catch (err: SSLException) {
                if (!err.isEarlyHandshakeEof()) throw err
            } catch (_: java.io.IOException) {
                Unit
            }
            catchUpBeforeReconnect = true
            if (receivedFrame) retryAttempt = 0
            delay(streamReconnectDelayMillis(retryAttempt))
            retryAttempt = (retryAttempt + 1).coerceAtMost(STREAM_RECONNECT_MAX_EXPONENT)
        }
    }

    private suspend fun handleGlobalEvent(offline: ConnectionOfflineStore, transport: ApiTransport, frame: SseFrame) {
        when (frame.event) {
            "change" -> {
                val record = decode(ChangeRecord.serializer(), frame.data.toByteArray(StandardCharsets.UTF_8))
                applyChangeRecords(offline, transport, listOf(record))
                offline.advanceDurableSeq(record.seq)
            }
            "ready" -> frame.id?.trim()?.toLongOrNull()?.let { offline.advanceDurableSeq(it) }
            "reset" -> {
                val seq = runCatching {
                    LumenBoxJson.default.parseToJsonElement(frame.data).jsonObject["durableSeq"]?.jsonPrimitive?.longOrNull
                }.getOrNull()
                reloadEverything(offline, transport)
                seq?.let { offline.advanceDurableSeq(it) }
            }
        }
    }

    /**
     * Subscribes to a conversation's live stream while it is open on screen
     * (`GET /api/v1/conversations/{id}/stream`): the agent's words as they come (`text`), a step
     * starting or ending (`step`), the turn's state (`turn`), a message taken or kept (`sent`,
     * `message`). Nothing is replayed, and the words shown live are replaced by the record's once
     * the turn is over.
     */
    suspend fun collectConversationStream(
        conversationId: String,
        onDraftUpdated: (LiveTurnDraft?) -> Unit = {},
    ) {
        val connector = sseConnectorProvider() ?: return
        turnEventStates.update { it - conversationId }
        try {
            connector.openSseStream(
                target = StreamTarget.CONVERSATION_STREAM,
                path = "/api/v1/conversations/${urlEncodePath(conversationId)}/stream",
                lastEventId = null,
            ).collect { frame ->
                when (applyConversationStreamFrame(conversationId, frame)) {
                    ConversationStreamEffect.NONE -> Unit
                    ConversationStreamEffect.MESSAGES_CHANGED -> refreshConversationMessages(conversationId)
                    ConversationStreamEffect.TURN_ENDED -> {
                        val endedDraft = _liveTurns.value[conversationId]
                        refreshConversationMessages(conversationId)
                        if (endedDraft != null && _liveTurns.value[conversationId] === endedDraft) {
                            clearLiveTurn(conversationId)
                        }
                    }
                }
                onDraftUpdated(_liveTurns.value[conversationId])
            }
        } finally {
            // The screen closed with a finished turn still showing: the record has its words now.
            val current = _liveTurns.value[conversationId]
            if (current != null && !current.isRunning) clearLiveTurn(conversationId)
        }
    }

    suspend fun collectOrganisationConversationStreamWithRecovery(
        conversationId: String,
        onDraftUpdated: (LiveTurnDraft?) -> Unit = {},
    ) {
        var retryAttempt = 0
        var catchUpBeforeReconnect = false
        while (true) {
            var receivedFrame = false
            try {
                if (catchUpBeforeReconnect) {
                    val liveDraft = _liveTurns.value[conversationId]
                    val reconciliation = liveTurnTextReconciliations[conversationId]
                    val baselineAgentMessageIds = reconciliation?.baselineAgentMessageIds.orEmpty()
                    val streamRevision = reconciliation?.streamRevision
                    val refreshedMessages = refreshConversationMessages(conversationId, requireConnection = true)
                    if (liveDraft != null && refreshedMessages.any { it.kind == "agent" && it.id !in baselineAgentMessageIds }) {
                        val conversation = refreshConversationSummary(conversationId)
                        // The catch-up itself trims what the server has saved from the draft, so the draft is
                        // not the object it was. Still the same turn, and nothing come from the stream since
                        // the catch-up began: the server's word that it has ended stands.
                        val standing = liveTurnTextReconciliations[conversationId]
                        if (conversation?.running == false &&
                            standing === reconciliation &&
                            standing?.streamRevision == streamRevision
                        ) {
                            clearLiveTurn(conversationId)
                            recordTurnState(conversationId, TurnEventState.Idle)
                        }
                    }
                    onDraftUpdated(_liveTurns.value[conversationId])
                }
                collectConversationStream(conversationId) { draft ->
                    receivedFrame = true
                    onDraftUpdated(draft)
                }
            } catch (err: CancellationException) {
                throw err
            } catch (err: ConversationNotFoundException) {
                throw err
            } catch (err: ApiEnvelopeException) {
                if (err.envelope.isAccessRemoved || !isRetryableHttpStatus(err.statusCode)) throw err
            } catch (err: HttpStatusException) {
                if (!isRetryableHttpStatus(err.statusCode)) throw err
            } catch (err: SSLException) {
                if (!err.isEarlyHandshakeEof()) throw err
            } catch (_: java.io.IOException) {
                Unit
            }
            catchUpBeforeReconnect = true
            if (receivedFrame) retryAttempt = 0
            delay(streamReconnectDelayMillis(retryAttempt))
            retryAttempt = (retryAttempt + 1).coerceAtMost(STREAM_RECONNECT_MAX_EXPONENT)
        }
    }

    /**
     * Handles one frame of a conversation's stream, deterministically (exposed for the live stream
     * and for tests): its name is the event's `kind` and its data a `ConversationEvent`.
     */
    fun applyConversationStreamFrame(conversationId: String, frame: SseFrame): ConversationStreamEffect {
        val event = runCatching { decode(ConversationEvent.serializer(), frame.data.toByteArray(StandardCharsets.UTF_8)) }.getOrNull()
            ?: return ConversationStreamEffect.NONE

        event.turnSnapshot?.let { snapshot ->
            val activeTurnId = snapshot.activeTurnId
            recordTurnState(conversationId, activeTurnId?.let { TurnEventState.Active(it) } ?: TurnEventState.Idle)
            val current = _liveTurns.value[conversationId]
            if (current != null && (activeTurnId == null || current.turnId != activeTurnId)) {
                clearLiveTurn(conversationId)
            } else if (current != null) {
                _liveTurns.value = _liveTurns.value + (conversationId to current.copy(isRunning = true))
            }
            return ConversationStreamEffect.MESSAGES_CHANGED
        }

        event.text?.let { text ->
            if (!isCurrentTurnEvent(conversationId, text.turnId)) return ConversationStreamEffect.NONE
            val turnId = turnIdForEvent(conversationId, text.turnId)
            appendLiveTurnText(conversationId, turnId, text.delta)
            return ConversationStreamEffect.NONE
        }
        event.step?.let { step ->
            if (!isCurrentTurnEvent(conversationId, step.turnId)) return ConversationStreamEffect.NONE
            val turnId = turnIdForEvent(conversationId, step.turnId)
            val status = when (step.state) {
                "started" -> ToolRunStatus.RUNNING
                "ended" -> if (step.ok == false) ToolRunStatus.FAILED else ToolRunStatus.COMPLETED
                else -> return ConversationStreamEffect.NONE
            }
            val entry = ToolTimelineEntry(id = step.phrase, name = step.phrase, status = OpenEnum.Known(status, status.wireName), summary = step.phrase)
            updateLiveTurn(conversationId, turnId) { prev ->
                val updated = prev.toolCalls.toMutableList()
                val index = updated.indexOfFirst { it.id == entry.id }
                if (index >= 0) updated[index] = entry else updated.add(entry)
                prev.copy(toolCalls = updated, isRunning = true)
            }
            return ConversationStreamEffect.NONE
        }
        event.turn?.let { turn ->
            when (turn.state) {
                "started" -> {
                    startTurn(conversationId, turn.turnId)
                }
                "ended", "failed" -> {
                    if (!isCurrentTurnEvent(conversationId, turn.turnId)) {
                        val stoppedDraft = _liveTurns.value[conversationId]
                        // A Stop acknowledgement can settle the UI before this terminal frame is delivered.
                        if (turnEventStates.value[conversationId] == TurnEventState.Idle &&
                            stoppedDraft != null && !stoppedDraft.isRunning &&
                            (turn.turnId == null || stoppedDraft.turnId == turn.turnId)
                        ) return ConversationStreamEffect.TURN_ENDED
                        return ConversationStreamEffect.NONE
                    }
                    turnIdForEvent(conversationId, turn.turnId)
                    recordTurnState(conversationId, TurnEventState.Idle)
                    _liveTurns.value[conversationId]?.let { current ->
                        _liveTurns.value = _liveTurns.value + (conversationId to current.copy(isRunning = false))
                    }
                    return ConversationStreamEffect.TURN_ENDED
                }
                "stopped" -> {
                    if (!isCurrentTurnEvent(conversationId, turn.turnId)) return ConversationStreamEffect.NONE
                    turnIdForEvent(conversationId, turn.turnId)
                    recordTurnState(conversationId, TurnEventState.Idle)
                    _liveTurns.value[conversationId]?.let { current ->
                        _liveTurns.value = _liveTurns.value + (conversationId to current.copy(isRunning = false))
                    }
                }
                else -> return ConversationStreamEffect.NONE
            }
            return ConversationStreamEffect.NONE
        }
        // A stream `sent` has no clientMessageId; only the POST ack identifies the local draft.
        if (event.sent != null) return ConversationStreamEffect.NONE
        event.message?.let { return ConversationStreamEffect.MESSAGES_CHANGED }
        return ConversationStreamEffect.NONE
    }

    // ---- 4. Idempotent Multimedia Uploads & Prompt Sending ----

    /**
     * Stages a user message and optional image/file/voice attachments into encrypted local storage
     * with deterministic `clientMessageId` and `Idempotency-Key`s, optimistically inserts the
     * pending message into the conversation timeline, and attempts immediate delivery (`docs/110 §2`).
     *
     * If offline or interrupted mid-upload/mid-POST, [flushPendingConversationsQueue] (or WorkManager)
     * resumes without re-uploading completed attachments or duplicating the conversation turn.
     *
     * Putting it in is all or nothing (`INV-2276`): should the phone fail to take any part of it —
     * a file, the message waiting for them, the message among its conversation's — what it did take
     * is taken back in the same breath, and nothing is left waiting. A share's files wait under a
     * local name that only an opening record carries, so one left behind would never go and never
     * be seen; and for any message, a try after a failure is the first, not a second beside it.
     * What the store holds in memory is taken back with it: the store changes that before it writes
     * a table out, so a line the cache did not take writing is read back until it is taken out.
     *
     * And the record that carries the message — what the outbox's worker sends by — is written
     * last, after everything else of it is in. The store writes a table to a temporary file and
     * moves it into place, so a record is on this phone's disk only from the moment its own writing
     * succeeded, and nothing is written after it: a putting in that stopped halfway left no record
     * to be carried, not by a worker running meanwhile, nor by the app started again. Should the
     * record's own writing fail, it is in what the store holds in memory, and nowhere else, and it
     * is taken out of there in the same breath. A message already waiting under the id given is not
     * written over: a second putting in that stopped halfway would take the first one with it.
     */
    suspend fun sendMessageWithAttachments(
        conversationId: String,
        text: String,
        attachments: List<LocalUploadAttachment> = emptyList(),
        explicitClientMessageId: String? = null,
        replacingRefusal: String? = null,
    ): CommittedMessage {
        val trimmedText = text.trim()
        if (trimmedText.isEmpty() && attachments.isEmpty()) {
            throw ConversationBoardException(ConversationBoardProblem.MESSAGE_EMPTY)
        }

        val offline = store.openOfflineStore(connectionId)
        val clientMessageId = explicitClientMessageId?.takeIf { it.isNotBlank() }
            ?: "cmsg_${UUID.randomUUID()}"
        val trace = store.sendTracing?.begin()
        val sendIdempotencyKey = UUID.randomUUID().toString()
        val nowIso = clock().toString()
        if (offline.get(STAGED_BUNDLES_TABLE, clientMessageId) != null) {
            throw ConversationBoardException(ConversationBoardProblem.MESSAGE_ALREADY_WAITING)
        }

        val staged = try {
            val uploadSpecs = attachments.map { att ->
                val blobKey = "${clientMessageId}_${att.localId}"
                offline.put(STAGED_BLOBS_TABLE, blobKey, att.bytes)
                StagedUploadSpec(
                    localId = att.localId,
                    fileName = att.fileName,
                    mimeType = att.mimeType,
                    kind = att.kind.wireName,
                    sizeBytes = att.bytes.size.toLong(),
                    uploadIdempotencyKey = UUID.randomUUID().toString(),
                    uploadedAttachmentId = null,
                )
            }
            val bundle = StagedPromptBundle(
                clientMessageId = clientMessageId,
                sendIdempotencyKey = sendIdempotencyKey,
                trace = trace,
                conversationId = conversationId,
                text = trimmedText,
                createdAt = nowIso,
                uploads = uploadSpecs,
                messagePostAttempted = false,
            )
            // The message among its conversation's first, and the record that carries it last: until
            // the record is in, nothing of this message is the outbox's to send.
            mergeMessagesIntoCache(offline, conversationId, listOf(bundle.pendingMessage()))
            offline.putJson(STAGED_BUNDLES_TABLE, clientMessageId, StagedPromptBundle.serializer(), bundle)
            bundle
        } catch (err: Throwable) {
            // Whole or not at all: what went in before it stopped is taken back — the message's line
            // in the conversation's cache too, where the cache took it and the record then did not go in.
            takeBackStaged(offline, conversationId, clientMessageId, attachments.map { it.localId })
            throw err
        }

        // Only retire the original files once the replacement has its own durable copy.
        if (replacingRefusal != null) {
            val original = offline.getJson(STAGED_BUNDLES_TABLE, replacingRefusal, StagedPromptBundle.serializer())
            if (original?.conversationId == conversationId && original.refusalReason != null) {
                deleteUndeliveredMessage(conversationId, replacingRefusal)
            }
        }

        // A message waiting under a conversation's local name is not the queue's to send — the queue
        // skips those, and they follow when the conversation is made. So the outbox's lock is not
        // waited for here, which the worker may be holding a while: putting them in is only putting
        // them in (`INV-2276`).
        if (!conversationId.startsWith(LEGACY_CONVERSATION_PREFIX)) flushPendingConversationsQueue()
        return readCachedMessages(conversationId).firstOrNull { it.clientMessageId == clientMessageId }
            ?: staged.pendingMessage()
    }

    suspend fun startSidechat(
        mainId: String,
        sidePoint: String,
        text: String,
        clientMessageId: String,
    ): String {
        require(text.isNotBlank() && text.length <= 20_000)
        val transport = checkNotNull(transportProvider())
        val payload = StartSidechat(sidePoint = sidePoint, clientMessageId = clientMessageId, text = text)
        val res = transport.send(
            TransportRequest(
                method = "POST",
                path = "/api/v1/conversations/${urlEncodePath(mainId)}/sidechats",
                headers = mapOf("Content-Type" to "application/json", "Accept" to "application/json"),
                body = LumenBoxJson.default.encodeToString(StartSidechat.serializer(), payload).toByteArray(),
                idempotencyKey = clientMessageId,
            ),
        )
        if (res.statusCode == 404) throw ConversationNotFoundException()
        throwIfError(res.statusCode, res.body)
        val ack = decode(MessageSent.serializer(), res.body)
        val id = ack.conversationId
        check(ack.clientMessageId == clientMessageId && id.isNotBlank() && id != mainId)
        val offline = store.openOfflineStore(connectionId)
        val first = CommittedMessage(
            id = ack.messageId, conversationId = id, clientMessageId = clientMessageId,
            role = messageRoleFor("person"), kind = "person", text = text, createdAt = ack.acceptedAt.isoInstant(),
        )
        mergeMessagesIntoCache(offline, id, listOf(first))
        // The source may be older than the page refreshed on return.
        val link = SidechatLink(conversationId = id, title = text.lineSequence().first().take(120))
        offline.updateJson(MESSAGES_TABLE, mainId, ListSerializer(CommittedMessage.serializer())) { rows ->
            rows.orEmpty().map { row ->
                if (row.sidePoint == sidePoint && row.sidechats.none { it.conversationId == id }) {
                    row.copy(sidechats = row.sidechats + link)
                } else row
            }
        }
        return id
    }

    /**
     * Presses an action on a card (`POST /api/v1/conversations/{id}/card-actions`: `CardAction`,
     * the card by its `surfaceId` and the action by the name its A2UI gives it), backed by the
     * idempotent outbound queue so transient drops replay safely.
     */
    suspend fun submitShowUiCardAction(
        conversationId: String,
        cardId: String,
        actionId: String,
        payload: JsonObject? = null,
        clientMessageId: String = "card_${UUID.randomUUID()}",
    ) {
        val offline = store.openOfflineStore(connectionId)
        val idempotencyKey = UUID.randomUUID().toString()
        val contextJson = payload?.takeIf { it.isNotEmpty() }?.toString()
        val payloadJson = LumenBoxJson.default.encodeToString(
            CardAction.serializer(),
            CardAction(clientMessageId = clientMessageId, surfaceId = cardId, action = actionId, contextJson = contextJson),
        )
        offline.enqueueOutboundAction(
            OutboundActionDraft(
                idempotencyKey = idempotencyKey,
                clientMessageId = clientMessageId,
                kind = "conversation_card_action",
                path = "/api/v1/conversations/${urlEncodePath(conversationId)}/card-actions",
                payloadJson = payloadJson,
                enqueuedAtEpochMillis = clock().toEpochMilli(),
            )
        )
        flushPendingCardActions()
    }

    suspend fun previewMessageExport(conversationId: String, messageIds: List<String>): MessageExport {
        val ids = messageIds.toList()
        val path = "/api/v1/conversations/${urlEncodePath(conversationId)}/message-export"
        suspend fun load() = checkNotNull(transportProvider()).readMessageExport(path, ids)
        return MessageExport(load(), ::load)
    }

    /** Stops the active agent turn in [conversationId] (`POST /api/v1/conversations/{id}/stop`). */
    suspend fun stopConversationTurn(conversationId: String) {
        val transport = transportProvider()
            ?: throw ConversationBoardException(ConversationBoardProblem.STOP_NOT_SENT_OFFLINE)
        val stoppingTurn = turnEventStates.value[conversationId] as? TurnEventState.Active
        val res = transport.send(
            TransportRequest(
                method = "POST",
                path = "/api/v1/conversations/${urlEncodePath(conversationId)}/stop",
                headers = mapOf("Accept" to "application/json"),
                idempotencyKey = UUID.randomUUID().toString(),
            )
        )
        throwIfError(res.statusCode, res.body)
        val activeTurn = turnEventStates.value[conversationId] as? TurnEventState.Active
        if (activeTurn != null && !activeTurn.matches(stoppingTurn)) return
        recordTurnState(conversationId, TurnEventState.Idle)
        setConversationRunningFlag(conversationId, false)
        val currentDraft = _liveTurns.value[conversationId]
        if (currentDraft != null) {
            _liveTurns.value = _liveTurns.value + (conversationId to currentDraft.copy(isRunning = false))
        }
    }

    /**
     * Flushes all staged multimedia uploads + prompts AND queued card actions in FIFO order.
     * Safe to invoke concurrently from UI coroutines and background `WorkManager` retries.
     */
    suspend fun flushPendingConversationsQueue(): Int = flushPendingConversationsQueue(target = null)

    suspend fun retryUndeliveredMessage(conversationId: String, clientMessageId: String): Int =
        flushPendingConversationsQueue(target = conversationId to clientMessageId)

    private suspend fun flushPendingConversationsQueue(target: Pair<String, String>?): Int = withOutboxLock { offline ->
        val transport = transportProvider() ?: return@withOutboxLock 0
        var deliveredCount = 0

        val bundles = stagedPromptsInOrder(offline).listIterator()
        val blockedConversations = mutableSetOf<String>()
        var refreshedUploadsFor: String? = null

        bundleLoop@ while (bundles.hasNext()) {
            val key = bundles.next().clientMessageId
            var currentBundle = offline.getJson(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer())
                ?: continue
            if (currentBundle.conversationId.startsWith(LEGACY_CONVERSATION_PREFIX)) continue
            if (currentBundle.conversationId in blockedConversations) continue
            if (target != null) {
                if (currentBundle.conversationId != target.first) continue
                if (key != target.second) {
                    if (currentBundle.uploadProblem != null) break
                    continue
                }
            }
            if (currentBundle.mayHavePosted) {
                try {
                    refreshConversationMessages(currentBundle.conversationId)
                } catch (err: Exception) {
                    if (err is CancellationException || err is ApiEnvelopeException && err.envelope.isAccessRemoved) throw err
                    // History can be unavailable; only an identical replay inside the host window is safe.
                }
                if (!offline.containsRow(STAGED_BUNDLES_TABLE, key)) {
                    deliveredCount++
                    continue
                }
                val first = Instant.parse(currentBundle.firstPostAt ?: currentBundle.createdAt)
                val now = clock()
                if (now < first || now >= first.plusSeconds(SAFE_REPLAY_SECONDS)) {
                    currentBundle = currentBundle.copy(uploadProblem = PendingUploadProblem.DELIVERY_UNCONFIRMED)
                    offline.putJsonIfPresent(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer(), currentBundle)
                }
            }
            if (currentBundle.uploadProblem != null) {
                if (target == null || currentBundle.uploadProblem?.canRetry == false) {
                    blockedConversations.add(currentBundle.conversationId)
                    continue
                }
                currentBundle = currentBundle.copy(uploadProblem = null)
                if (!offline.putJsonIfPresent(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer(), currentBundle)) continue
            }
            val wasPosted = currentBundle.mayHavePosted
            currentBundle = currentBundle.copy(messagePostAttempted = wasPosted)
            var uploadFailed = false

            // Step A: Upload any attachment that does not yet have an uploadedAttachmentId
            val updatedSpecs = currentBundle.uploads.toMutableList()
            for (idx in updatedSpecs.indices) {
                val spec = updatedSpecs[idx]
                if (spec.uploadedAttachmentId != null) continue
                val blobKey = "${currentBundle.clientMessageId}_${spec.localId}"
                val bytes = offline.get(STAGED_BLOBS_TABLE, blobKey)
                if (!offline.containsRow(STAGED_BUNDLES_TABLE, key)) continue@bundleLoop
                if (bytes == null) {
                    store.onDelivery(key, false)
                    offline.putJsonIfPresent(
                        STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer(),
                        currentBundle.copy(uploadProblem = PendingUploadProblem.SOURCE_MISSING),
                    )
                    blockedConversations.add(currentBundle.conversationId)
                    continue@bundleLoop
                }

                // `POST /uploads?conversationId=…&name=…`: the body is the file's bytes, `Content-Type` its type.
                val uploadRes = try {
                    transport.send(
                        TransportRequest(
                            method = "POST",
                            path = "/api/v1/uploads?conversationId=${urlEncode(currentBundle.conversationId)}&name=${urlEncode(spec.fileName)}",
                            headers = mapOf(
                                "Content-Type" to spec.mimeType,
                                "Accept" to "application/json",
                            ),
                            body = bytes,
                            idempotencyKey = spec.uploadIdempotencyKey,
                        )
                    )
                } catch (err: Throwable) {
                    if (err is CancellationException || err is ApiEnvelopeException && err.envelope.isAccessRemoved) throw err
                    uploadFailed = true
                    break
                }

                if (uploadRes.statusCode in 400..499 && uploadRes.statusCode !in setOf(408, 425, 429)) {
                    store.onDelivery(key, false)
                }
                if (uploadRes.statusCode == 401) {
                    throwIfError(uploadRes.statusCode, uploadRes.body)
                }
                if (uploadRes.statusCode !in 200..299) {
                    if (uploadRes.statusCode == 503 && ApiErrorEnvelope.inBody(uploadRes.body)?.code == "box-not-running") {
                        offline.putJsonIfPresent(
                            STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer(),
                            currentBundle.copy(uploadProblem = PendingUploadProblem.SANDBOX_NOT_RUNNING),
                        )
                        blockedConversations.add(currentBundle.conversationId)
                        continue@bundleLoop
                    }
                    uploadFailed = true
                    break
                }

                val upload = decode(Upload.serializer(), uploadRes.body)
                updatedSpecs[idx] = spec.copy(uploadedAttachmentId = upload.id)
                currentBundle = currentBundle.copy(uploads = updatedSpecs)
                // Persist progress immediately so a drop on attachment #2 never re-uploads attachment #1!
                if (!offline.putJsonIfPresent(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer(), currentBundle)) {
                    continue@bundleLoop
                }
            }

            if (uploadFailed) break

            offline.beginConversationSubmission(key)
            try {
                // Step B: Send the prompt referencing the uploaded attachmentIds with stable Idempotency-Key + clientMessageId
                val attachmentIds = currentBundle.uploads.mapNotNull { it.uploadedAttachmentId }
                val reqBytes = LumenBoxJson.default.encodeToString(
                    SendMessage.serializer(),
                    SendMessage(
                        clientMessageId = currentBundle.sendClientMessageId ?: key,
                        text = currentBundle.text,
                        attachmentIds = attachmentIds.takeIf { it.isNotEmpty() },
                    ),
                ).toByteArray(StandardCharsets.UTF_8)

                val beforePost = currentBundle
                if (!wasPosted) {
                    currentBundle = currentBundle.copy(messagePostAttempted = true, firstPostAt = clock().toString())
                    if (!offline.putJsonIfPresent(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer(), currentBundle)) continue
                }
                val msgRes = try {
                    if (!offline.containsRow(STAGED_BUNDLES_TABLE, key)) continue
                    transport.send(
                        TransportRequest(
                            method = "POST",
                            path = "/api/v1/conversations/${urlEncodePath(currentBundle.conversationId)}/messages",
                            headers = mapOf(
                                "Content-Type" to "application/json",
                                "Accept" to "application/json",
                                "Accept-Language" to languageTag(),
                            ),
                            body = reqBytes,
                            idempotencyKey = currentBundle.sendIdempotencyKey,
                            sendTrace = store.sendTracing?.header(currentBundle.trace),
                        )
                    )
                } catch (err: Throwable) {
                    if (!wasPosted && err is OrganisationAuthException) {
                        offline.putJsonIfPresent(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer(), beforePost)
                    }
                    if (err is CancellationException || err is ApiEnvelopeException && err.envelope.isAccessRemoved) throw err
                    break
                }

                if (msgRes.statusCode == 401) {
                    store.onDelivery(key, false)
                    throwIfError(msgRes.statusCode, msgRes.body)
                }
                val refusal = if (msgRes.statusCode >= 400) ApiErrorEnvelope.inBody(msgRes.body) else null
                val errorCode = refusal?.code
                if (msgRes.statusCode == 409 && errorCode == "model-not-configured") {
                    store.onDelivery(key, false)
                    val next = if (wasPosted) {
                        currentBundle.copy(uploadProblem = PendingUploadProblem.DELIVERY_UNCONFIRMED)
                    } else {
                        // The host caches even refusals under both IDs. Change them only for a known first rejection.
                        currentBundle.copy(
                            sendClientMessageId = "cmsg_${UUID.randomUUID()}",
                            sendIdempotencyKey = UUID.randomUUID().toString(),
                            uploadProblem = PendingUploadProblem.MODEL_NOT_CONFIGURED,
                            messagePostAttempted = false,
                        )
                    }
                    offline.putJsonIfPresent(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer(), next)
                    blockedConversations.add(currentBundle.conversationId)
                    continue
                }
                if (attachmentIds.isNotEmpty() && msgRes.statusCode == 400 && errorCode == "upload-unknown") {
                    val problem = when {
                        wasPosted -> PendingUploadProblem.DELIVERY_UNCONFIRMED
                        currentBundle.uploads.any { !offline.containsRow(STAGED_BLOBS_TABLE, "${key}_${it.localId}") } ->
                            PendingUploadProblem.SOURCE_MISSING
                        refreshedUploadsFor == key -> PendingUploadProblem.UPLOADS_REJECTED
                        else -> null
                    }
                    if (problem != null) store.onDelivery(key, false)
                    val next = if (wasPosted || problem == PendingUploadProblem.SOURCE_MISSING) {
                        currentBundle.copy(uploadProblem = problem)
                    } else {
                        // The first message POST was refused before admission. Upload and POST keys
                        // can both replay old answers; change them, but never change clientMessageId.
                        currentBundle.copy(
                            sendIdempotencyKey = UUID.randomUUID().toString(),
                            uploads = currentBundle.uploads.map {
                                it.copy(uploadIdempotencyKey = UUID.randomUUID().toString(), uploadedAttachmentId = null)
                            },
                            uploadProblem = problem,
                            messagePostAttempted = false,
                        )
                    }
                    if (offline.putJsonIfPresent(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer(), next)) {
                        if (problem == null) {
                            refreshedUploadsFor = key
                            bundles.previous()
                        } else {
                            blockedConversations.add(currentBundle.conversationId)
                        }
                    }
                    continue
                }
                if (msgRes.statusCode in 400..499 && msgRes.statusCode !in setOf(408, 425, 429)) {
                    store.onDelivery(key, false)
                    val uncertain = wasPosted || errorCode == "api-idempotency-conflict" || refusal == null
                    val next = currentBundle.copy(
                        // Older readers also keep this non-retryable; the reason distinguishes a refusal.
                        uploadProblem = PendingUploadProblem.DELIVERY_UNCONFIRMED,
                        messagePostAttempted = uncertain,
                        refusalReason = if (uncertain) null else refusal?.error,
                    )
                    offline.putJsonIfPresent(STAGED_BUNDLES_TABLE, key, StagedPromptBundle.serializer(), next)
                    blockedConversations.add(currentBundle.conversationId)
                    continue
                }
                if (msgRes.statusCode !in 200..299) break
                val ack = runCatching { decode(MessageSent.serializer(), msgRes.body) }.getOrNull() ?: break
                if (ack.messageId.isBlank() || ack.conversationId != currentBundle.conversationId ||
                    ack.clientMessageId != (currentBundle.sendClientMessageId ?: key)) break

                val committed = currentBundle.accepted(ack.messageId, ack.acceptedAt.isoInstant())
                mergeMessagesIntoCache(offline, currentBundle.conversationId, listOf(committed))
                removeUndeliveredMessage(offline, currentBundle.conversationId, key)
                store.onDelivery(key, true)
                deliveredCount += 1
            } finally {
                offline.endConversationSubmission()
            }
        }

        if (target == null) deliveredCount += flushPendingCardActionsInternal(transport, offline)
        deliveredCount
    }

    private suspend fun flushPendingCardActions(): Int = withOutboxLock { offline ->
        val transport = transportProvider() ?: return@withOutboxLock 0
        flushPendingCardActionsInternal(transport, offline)
    }

    private suspend fun flushPendingCardActionsInternal(
        transport: ApiTransport,
        offline: ConnectionOfflineStore,
    ): Int {
        var sent = 0
        val cardActions = offline.pendingOutboundActions()
            .filter { it.kind == "conversation_card_action" }
        for (pending in cardActions) {
            val res = try {
                transport.send(
                    TransportRequest(
                        method = "POST",
                        path = pending.path,
                        headers = mapOf("Content-Type" to "application/json", "Accept" to "application/json"),
                        body = pending.payloadJson.toByteArray(StandardCharsets.UTF_8),
                        idempotencyKey = pending.idempotencyKey,
                    )
                )
            } catch (err: Throwable) {
                if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) throw err
                break
            }
            if (res.statusCode == 401) {
                throwIfError(res.statusCode, res.body)
            }
            if (res.statusCode in 200..299 || res.statusCode == 409) {
                if (res.statusCode in 200..299) {
                    _acceptedCardActions.value = _acceptedCardActions.value.toList().takeLast(127).toSet() + pending.clientMessageId
                }
                offline.acknowledgeOutboundAction(pending.clientMessageId)
                sent += 1
            } else {
                break
            }
        }
        return sent
    }

    // ---- 5. Work, Board & Short-Lived Deliverable Preview ----

    suspend fun refreshWorkItems(
        stateFilter: String? = null,
        agentId: String? = null,
        waitsOnMe: Boolean? = null,
        limit: Int = 50,
        // What was made for one top-level work (`GET /work?topLevelId=`): the breakdown of a task (`INV-2762`).
        topLevelId: String? = null,
    ): List<WorkItemSummary> {
        val transport = transportProvider() ?: return cachedWorkItems(stateFilter, agentId, waitsOnMe, topLevelId)
        val query = buildList {
            add("limit=${limit.coerceIn(1, 100)}")
            if (!stateFilter.isNullOrBlank()) add("state=${urlEncode(stateFilter)}")
            if (!agentId.isNullOrBlank()) add("agentId=${urlEncode(agentId)}")
            if (waitsOnMe != null) add("waitsOnMe=$waitsOnMe")
            if (!topLevelId.isNullOrBlank()) add("topLevelId=${urlEncode(topLevelId)}")
        }.joinToString("&")
        // A page that cannot be read leaves what was kept before it — under the same question.
        val page = fetch(transport, "/api/v1/work?$query", WorkPage.serializer()) ?: return cachedWorkItems(stateFilter, agentId, waitsOnMe, topLevelId)
        val items = page.items.map { it.toDomain() }
        if (stateFilter == null && agentId == null && waitsOnMe == null && topLevelId == null) {
            putWorkItems(store.openOfflineStore(connectionId), items)
        }
        return items
    }

    /**
     * Every page of the work list under one question (`INV-2762`), for a list that filters what it
     * shows: a task on the second page is as much on the list as one on the first, so the pages
     * are followed before anything is left out. A page that cannot be read ends the reading with
     * what was read before it, and the read says it is not the whole; with no way to ask, what
     * was kept is handed back the same way.
     */
    suspend fun readAllWorkItems(
        stateFilter: String? = null,
        agentId: String? = null,
        waitsOnMe: Boolean? = null,
        limit: Int = 50,
        maxPages: Int = 10,
        includeCounts: Boolean = false,
    ): WorkListRead {
        val transport = transportProvider()
            ?: return WorkListRead(cachedWorkItems(stateFilter, agentId, waitsOnMe, null), complete = false)
        val items = ArrayList<WorkItemSummary>()
        var cursor: String? = null
        var counts: WorkPageCounts? = null
        var pages = 0
        while (true) {
            pages += 1
            val query = buildList {
                add("limit=${limit.coerceIn(1, 100)}")
                if (!stateFilter.isNullOrBlank()) add("state=${urlEncode(stateFilter)}")
                if (!agentId.isNullOrBlank()) add("agentId=${urlEncode(agentId)}")
                if (waitsOnMe != null) add("waitsOnMe=$waitsOnMe")
                if (!cursor.isNullOrBlank()) add("cursor=${urlEncode(cursor)}")
            }.joinToString("&")
            val path = "/api/v1/work?$query"
            val page = if (includeCounts && pages == 1) {
                try {
                    fetch(transport, "$path&includeCounts=true", WorkPage.serializer())
                } catch (err: ApiEnvelopeException) {
                    if (err.envelope.code != "api-param-unknown") throw err
                    fetch(transport, path, WorkPage.serializer())
                }
            } else {
                fetch(transport, path, WorkPage.serializer())
            } ?: break
            if (pages == 1) counts = page.counts
            items += page.items.map { it.toDomain() }
            if (page.nextCursor.isNullOrBlank()) {
                if (stateFilter == null && agentId == null && waitsOnMe == null) {
                    putWorkItems(store.openOfflineStore(connectionId), items)
                }
                return WorkListRead(items, complete = true, counts = counts)
            }
            cursor = page.nextCursor
            if (pages >= maxPages) break
        }
        return WorkListRead(items, complete = false, counts = counts)
    }

    /**
     * What was made for one top-level piece of work — the breakdown of a task (`INV-2762`) — with
     * every page followed, so a task with more than a page of sub-tasks is shown whole. A page
     * that cannot be read ends the reading with what was read before it, and the read says it is
     * not the whole of it: half a tree is not shown as the tree. Nothing here touches the kept
     * list of work: this is one task's tree, not the list.
     */
    suspend fun readWorkUnder(topLevelId: String, limit: Int = 50, maxPages: Int = 10): WorkUnderRead {
        val transport = transportProvider() ?: return WorkUnderRead(emptyList(), complete = false)
        val items = ArrayList<WorkItemSummary>()
        var cursor: String? = null
        var pages = 0
        while (true) {
            pages += 1
            val query = buildList {
                add("topLevelId=${urlEncode(topLevelId)}")
                add("limit=${limit.coerceIn(1, 100)}")
                if (!cursor.isNullOrBlank()) add("cursor=${urlEncode(cursor)}")
            }.joinToString("&")
            val page = fetch(transport, "/api/v1/work?$query", WorkPage.serializer()) ?: break
            items += page.items.map { it.toDomain() }
            cursor = page.nextCursor?.takeIf { it.isNotBlank() } ?: return WorkUnderRead(items, complete = true)
            if (pages >= maxPages) break
        }
        return WorkUnderRead(items, complete = false)
    }

    /**
     * What was kept of the work list, asked the same question the page that could not be read was
     * asked (`INV-2760`): a caller counting what is under way must not be handed what is done.
     */
    private fun cachedWorkItems(
        stateFilter: String?,
        agentId: String?,
        waitsOnMe: Boolean?,
        // What was made for one top-level work: asked of what was kept too, so a tree is not handed another tree's.
        topLevelId: String? = null,
    ): List<WorkItemSummary> =
        readCachedWorkItems().filter { item ->
            (stateFilter.isNullOrBlank() || item.state.rawValue == stateFilter) &&
                (agentId.isNullOrBlank() || item.agentId == agentId) &&
                (waitsOnMe == null || item.waitsOnMe == waitsOnMe) &&
                (topLevelId.isNullOrBlank() || item.topLevelId == topLevelId)
        }

    /** `GET /api/v1/work/{id}`: one piece of work, as a change record is followed to it. */
    suspend fun getWork(workId: String, transportOverride: ApiTransport? = null): WorkItemSummary? {
        val transport = transportOverride ?: transportProvider() ?: return readCachedWorkItems().firstOrNull { it.id == workId }
        val work = fetch(transport, "/api/v1/work/${urlEncodePath(workId)}", Work.serializer()) ?: return null
        val item = work.toDomain()
        val cached = readCachedWorkItems()
        if (cached.firstOrNull { it.id == workId } != item) {
            putWorkItems(store.openOfflineStore(connectionId), cached.filterNot { it.id == workId } + item)
        }
        return item
    }

    /**
     * `GET /api/v1/work/{id}/history`: who did what to it, oldest first, as the contract orders a
     * page of it — the story reads down the page (`INV-2762`).
     */
    suspend fun getWorkHistory(workId: String, limit: Int = 50, cursor: String? = null): List<WorkChange> {
        val transport = transportProvider() ?: return emptyList()
        val query = buildList {
            add("limit=${limit.coerceIn(1, 100)}")
            if (!cursor.isNullOrBlank()) add("cursor=${urlEncode(cursor)}")
        }.joinToString("&")
        return fetch(transport, "/api/v1/work/${urlEncodePath(workId)}/history?$query", WorkChangePage.serializer())?.items.orEmpty()
    }

    /**
     * The whole of a task's history, oldest first, so that its last change is the last line
     * (`INV-2762`): a task with more than a page of changes is not shown without its latest. A
     * page that cannot be read ends the reading with what was read before it, and the read says it
     * is not the whole of it; with no way to ask, the same is said of nothing.
     */
    suspend fun readAllWorkHistory(workId: String, limit: Int = 50, maxPages: Int = 10): WorkHistoryRead {
        val transport = transportProvider() ?: return WorkHistoryRead(emptyList(), complete = false)
        val changes = ArrayList<WorkChange>()
        var cursor: String? = null
        var pages = 0
        while (true) {
            pages += 1
            val query = buildList {
                add("limit=${limit.coerceIn(1, 100)}")
                if (!cursor.isNullOrBlank()) add("cursor=${urlEncode(cursor)}")
            }.joinToString("&")
            val page = fetch(transport, "/api/v1/work/${urlEncodePath(workId)}/history?$query", WorkChangePage.serializer()) ?: break
            changes += page.items
            cursor = page.nextCursor?.takeIf { it.isNotBlank() } ?: return WorkHistoryRead(changes, complete = true)
            if (pages >= maxPages) break
        }
        return WorkHistoryRead(changes, complete = false)
    }

    /** `GET /api/v1/agents/{id}`. */
    suspend fun getAgent(agentId: String): Agent? {
        val transport = transportProvider() ?: return null
        return fetch(transport, "/api/v1/agents/${urlEncodePath(agentId)}", Agent.serializer())
    }

    suspend fun refreshBoard(): BoardSnapshot {
        val transport = transportProvider() ?: return readCachedBoard()
        val wire = fetch(transport, "/api/v1/board?limit=100", Board.serializer()) ?: return readCachedBoard()
        val snapshot = wire.toDomain()
        store.openOfflineStore(connectionId).putJson(BOARD_TABLE, BOARD_ROW, BoardSnapshot.serializer(), snapshot)
        return snapshot
    }

    suspend fun loadAttachmentImage(conversationId: String, attachment: AttachmentSummary, cachedSha256: String?): AttachmentImage =
        fetchAttachmentImage(transportProvider, conversationId, attachment, cachedSha256)

    /**
     * Resolves a short-lived link from `GET /api/v1/deliverables/{id}` (`docs/106 §4.2`): good for
     * five minutes, for this device, no credential in it. Reuses an in-memory ticket only while its
     * `urlExpiresAt` remains safely in the future. `url` is a path on the server; when the server's
     * origin is known here it is made absolute, else fetch it with [downloadDeliverable].
     */
    suspend fun resolveDeliverablePreview(
        deliverableId: String,
        forceRefresh: Boolean = false,
    ): DeliverablePreviewTicket {
        val now = clock()
        if (!forceRefresh) {
            previewCache[deliverableId]?.let { cached ->
                val exp = runCatching { Instant.parse(cached.expiresAt) }.getOrNull()
                if (exp != null && now.plusSeconds(linkExpirySafetySkewSeconds).isBefore(exp)) {
                    return cached
                }
            }
        }
        val transport = transportProvider()
            ?: throw ConversationBoardException(ConversationBoardProblem.PREVIEW_LINK_OFFLINE)
        val wire = fetch(transport, "/api/v1/deliverables/${urlEncodePath(deliverableId)}", Deliverable.serializer())
            ?: throw ConversationBoardException(ConversationBoardProblem.DELIVERABLE_MISSING)
        var ticket = wire.toDomain()
        if (ticket.url.startsWith("/")) {
            serverOriginProvider()?.trimEnd('/')?.let { origin -> ticket = ticket.copy(url = origin + ticket.url) }
        }
        previewCache[deliverableId] = ticket
        return ticket
    }

    /** Tell can send a file without any board work. Open the retained copy, never the box path. */
    suspend fun resolveAttachmentPreview(conversationId: String, file: AttachmentSummary): DeliverablePreviewTicket {
        val id = file.attachmentId?.takeIf { it.isNotBlank() && !file.unavailable }
            ?: throw ConversationBoardException(ConversationBoardProblem.DELIVERABLE_MISSING)
        val transport = transportProvider()
            ?: throw ConversationBoardException(ConversationBoardProblem.PREVIEW_LINK_OFFLINE)
        val path = "/api/v1/attachments/${urlEncodePath(id)}"
        val wire = fetch(transport, path, Attachment.serializer())
            ?: throw ConversationBoardException(ConversationBoardProblem.DELIVERABLE_MISSING)
        if (wire.id != id || wire.conversationId != conversationId || wire.name != file.name ||
            !wire.hasValidContentLink(path) || wire.sizeBytes < 0 ||
            (file.sizeBytes != null && wire.sizeBytes != file.sizeBytes)
        ) throw ConversationBoardException(ConversationBoardProblem.DELIVERABLE_MISSING)
        return DeliverablePreviewTicket(
            id, wire.name, wire.mimeType, wire.sizeBytes, wire.url, wire.urlExpiresAt.isoInstant(),
            sha256 = wire.sha256, sourceAttachment = file,
        )
    }

    /** Only automatically fetch this installation's own content route, never a third-party URL. */
    suspend fun readMarkdownPreview(ticket: DeliverablePreviewTicket): String? {
        val limit = 256 * 1024
        if (ticket.sizeBytes != null && ticket.sizeBytes !in 0L..limit.toLong()) return null
        val origin = serverOriginProvider()?.trimEnd('/').orEmpty()
        val path = ticket.url.removePrefix(origin)
        val route = if (ticket.sourceAttachment != null) "attachments" else "deliverables"
        if (path.substringBefore('?') != "/api/v1/$route/${urlEncodePath(ticket.id)}/content") return null
        val bytes = downloadDeliverable(ticket.copy(url = path))
        return bytes.takeIf { it.size <= limit }?.decodeToString(throwOnInvalidSequence = true)
    }

    /** `GET /api/v1/deliverables/{id}/content`: the deliverable's bytes, through this installation's own transport. */
    suspend fun downloadDeliverable(ticket: DeliverablePreviewTicket): ByteArray {
        val transport = transportProvider()
            ?: throw ConversationBoardException(ConversationBoardProblem.DELIVERABLE_DOWNLOAD_OFFLINE)
        val path = serverOriginProvider()?.trimEnd('/')?.let { origin -> ticket.url.removePrefix(origin) } ?: ticket.url
        val res = transport.send(TransportRequest(method = "GET", path = path, headers = mapOf("Accept" to "*/*")))
        when (res.statusCode) {
            404 -> throw ConversationBoardException(ConversationBoardProblem.DELIVERABLE_MISSING)
            410 -> throw ConversationBoardException(ConversationBoardProblem.DELIVERABLE_LINK_EXPIRED)
        }
        throwIfError(res.statusCode, res.body)
        if (ticket.sourceAttachment != null &&
            (res.body.size.toLong() != ticket.sizeBytes || attachmentDigest(res.body) != ticket.sha256)
        ) throw ConversationBoardException(ConversationBoardProblem.DELIVERABLE_MISSING)
        return res.body
    }

    // ---- Internal Helpers ----

    private fun mergeMessagesIntoCache(
        offline: ConnectionOfflineStore,
        conversationId: String,
        incoming: List<CommittedMessage>,
    ): List<CommittedMessage> {
        val ordered = offline.updateJson(MESSAGES_TABLE, conversationId, ListSerializer(CommittedMessage.serializer())) { cached ->
            mergeCachedMessages(cached.orEmpty(), incoming)
        }
        reconcileLiveTurnText(conversationId, ordered)
        return withPendingDelivery(offline, ordered)
    }

    private fun mergeCachedMessages(
        cached: List<CommittedMessage>,
        incoming: List<CommittedMessage>,
    ): List<CommittedMessage> {
        val current = cached.toMutableList()
        for (msg in incoming) {
            val matches = current.filter { existing ->
                existing.id == msg.id ||
                    (!msg.clientMessageId.isNullOrBlank() && existing.clientMessageId == msg.clientMessageId &&
                        (msg.pendingSend || existing.pendingSend || (msg.sentIds.isEmpty() && existing.sentIds.isEmpty()))) ||
                    (existing.clientMessageId != null && existing.id in msg.sentIds) ||
                    (msg.clientMessageId != null && msg.id in existing.sentIds)
            }
            // Never let an optimistic pendingSend overwrite an already server-committed message!
            if (msg.pendingSend && matches.any { !it.pendingSend }) continue
            val canonical = msg.takeIf { it.sentIds.isNotEmpty() }
                ?: matches.firstOrNull { it.sentIds.isNotEmpty() }
            val merged = if (canonical != null) {
                canonical.copy(
                    clientMessageId = msg.clientMessageId ?: matches.firstNotNullOfOrNull { it.clientMessageId },
                    attachments = (sequenceOf(canonical) + matches.asSequence() + sequenceOf(msg))
                        .filterNot { it.pendingSend }
                        .flatMap { it.attachments.asSequence() }
                        .distinctBy { it.id }
                        .toList(),
                )
            } else {
                msg
            }
            current.removeAll(matches.toSet())
            current.add(merged)
        }
        return current.sortedWith(compareBy<CommittedMessage> { it.createdAt }.thenBy { it.id })
    }

    private fun updateLiveTurn(
        conversationId: String,
        turnId: String? = null,
        transform: (LiveTurnDraft) -> LiveTurnDraft,
    ) {
        val existing = _liveTurns.value[conversationId]
        if (existing != null && ((turnId != null && existing.turnId != turnId) || (turnId == null && !existing.isRunning))) {
            clearLiveTurn(conversationId)
        }
        val prev = _liveTurns.value[conversationId] ?: run {
            val baseline = readCachedMessages(conversationId)
            liveTurnTextReconciliations[conversationId] = LiveTurnTextReconciliation(
                turnId = turnId ?: "turn_live",
                baselineAgentMessageIds = baseline.asSequence().filter { it.kind == "agent" }.map { it.id }.toSet(),
                // Exclude optimistic pendingSend drafts: they carry the phone's clock before POST ack.
                baselineEdge = baseline
                    .asSequence()
                    .filterNot { it.pendingSend }
                    .mapNotNull(::messageOrderOf)
                    .maxOrNull(),
            )
            LiveTurnDraft(conversationId = conversationId, turnId = turnId ?: "turn_live")
        }
        _liveTurns.value = _liveTurns.value + (conversationId to transform(prev))
    }

    private fun appendLiveTurnText(conversationId: String, turnId: String?, delta: String) {
        updateLiveTurn(conversationId, turnId) { prev ->
            val reconciliation = checkNotNull(liveTurnTextReconciliations[conversationId])
            reconciliation.streamedResponseText += delta
            reconciliation.streamRevision += 1
            prev.copy(
                responseText = reconciliation.streamedResponseText.removePrefix(reconciliation.persistedResponseText),
                isRunning = true,
            )
        }
        reconcileLiveTurnText(conversationId, readCachedMessages(conversationId))
    }

    /**
     * Trims what the server has saved of this turn from the words shown live (`INV-2660`),
     * so the bubble shows only what is not saved yet.
     *
     * A record cuts nothing unless it is of this turn (`INV-2766`): it stands after the newest
     * record the draft began on, in the server's own order. An earlier turn's record that lands
     * after the draft began has the same words as this turn's beginning, and would cut words
     * nothing was saved for. Order is compared, not time against the phone's clock: the stream
     * carries no time, and the two clocks need not agree. A record without a time of its own
     * cannot be placed this way, and goes by its words alone.
     *
     * What is saved is what the records hold, each taken for what it holds, in the server's
     * order. A record is taken as it stands now — a new piece, or the same record grown, in place
     * of what was taken from it before — and is not taken again while it holds the same words:
     * two records can hold the same piece, and a refresh brings the same records back. Which is
     * which goes by the record and not by its words: a new record that begins with what another
     * one holds is its own piece.
     *
     * What a turn said is a run of the words from the start, so what the records hold together is
     * either the start of what this phone received, or more than it — the stream replays nothing,
     * so words that arrived while this phone was away are known only from the record, which is
     * what was said: it is all saved, and the words this phone holds are made whole from it, or
     * the next word received could never line up with the record again.
     *
     * A record that fits neither way is not taken, and stops nothing: the records after it are
     * still looked at, since a record not yet placeable can sit among them. Nothing is guessed —
     * the live words stay as they are. Shown twice for a moment is better than cut before its time.
     */
    private fun reconcileLiveTurnText(conversationId: String, messages: List<CommittedMessage>) {
        val draft = _liveTurns.value[conversationId] ?: return
        if (!draft.isRunning) return
        val reconciliation = liveTurnTextReconciliations[conversationId] ?: return
        if (draft.turnId != reconciliation.turnId) return

        // The records to look at: of this turn, and not taken for the words they hold now.
        val lookedAt = messages.filter { message ->
            message.kind == "agent" &&
                message.id !in reconciliation.baselineAgentMessageIds &&
                !savedBeforeDraft(message, reconciliation.baselineEdge) &&
                reconciliation.appliedRecordTexts[message.id] != message.text
        }

        var taken = false
        // In the server's order, so that a record is looked at once everything before it has been taken.
        for (message in inServerOrder(lookedAt)) {
            // What is saved once this record is taken as it stands now.
            val saved = savedTextOf(messages, reconciliation.appliedRecordTexts, now = message)
            val received = reconciliation.streamedResponseText
            when {
                // What this phone heard begins with all of it.
                received.startsWith(saved) -> Unit
                // More than this phone heard: the records are what was said, missed words included.
                saved.length > received.length && saved.startsWith(received) ->
                    reconciliation.streamedResponseText = saved
                // Not placeable yet: looked past, not stopped at.
                else -> continue
            }
            reconciliation.appliedRecordTexts[message.id] = message.text
            taken = true
        }
        if (taken) reconciliation.persistedResponseText = savedTextOf(messages, reconciliation.appliedRecordTexts, now = null)

        val current = _liveTurns.value[conversationId] ?: return
        val unsavedSuffix = reconciliation.streamedResponseText.removePrefix(reconciliation.persistedResponseText)
        if (current.responseText != unsavedSuffix) {
            _liveTurns.value = _liveTurns.value + (conversationId to current.copy(responseText = unsavedSuffix))
        }
    }

    /**
     * Whether a record stood before a draft began: an earlier turn's, by the server's own order.
     * A record without a parseable server timestamp cannot be placed this way, and is not said to
     * be either's.
     */
    private fun savedBeforeDraft(message: CommittedMessage, baselineEdge: MessageOrder?): Boolean {
        val edge = baselineEdge ?: return false
        val order = messageOrderOf(message) ?: return false
        return order <= edge
    }

    /**
     * The records in the server's order: by the moment each was saved, and not by how its time is
     * written — two records within one second can be written with different fractional widths.
     * A record without a time of its own cannot be placed, and comes first, as it does in the list.
     */
    private fun inServerOrder(messages: List<CommittedMessage>): List<CommittedMessage> =
        messages.sortedWith(compareBy(nullsFirst(naturalOrder<MessageOrder>())) { messageOrderOf(it) })

    /** What the records taken as saved hold, in the server's order — with [now] as it stands in place of what was taken from it before. */
    private fun savedTextOf(messages: List<CommittedMessage>, applied: Map<String, String>, now: CommittedMessage?): String =
        inServerOrder(messages.filter { it.id in applied || it.id == now?.id }).joinToString("") { message ->
            if (now != null && message.id == now.id) now.text else applied.getValue(message.id)
        }

    private fun messageOrderOf(message: CommittedMessage): MessageOrder? {
        val instant = parseMessageInstant(message.createdAt) ?: return null
        return MessageOrder(instant, message.id)
    }

    private fun parseMessageInstant(raw: String): Instant? {
        if (raw == EARLIEST_INSTANT) return null
        return runCatching { Instant.parse(raw) }.getOrElse {
            runCatching { OffsetDateTime.parse(raw).toInstant() }.getOrNull()
        }
    }

    private fun isCurrentTurnEvent(conversationId: String, turnId: String?): Boolean {
        return when (val state = turnEventStates.value[conversationId]) {
            null -> true
            TurnEventState.Idle -> false
            is TurnEventState.Active -> state.turnId == null || turnId == null || state.turnId == turnId
        }
    }

    private fun turnIdForEvent(conversationId: String, turnId: String?): String? {
        when (val state = turnEventStates.value[conversationId]) {
            null -> recordTurnState(conversationId, TurnEventState.Active(turnId))
            is TurnEventState.Active -> if (state.turnId == null && turnId != null) {
                bindLiveTurnIdentity(conversationId, turnId)
                recordTurnState(conversationId, state.copy(turnId = turnId))
            }
            else -> Unit
        }
        return turnId ?: (turnEventStates.value[conversationId] as? TurnEventState.Active)?.turnId
    }

    private fun startTurn(conversationId: String, turnId: String?) {
        val state = turnEventStates.value[conversationId]
        val current = _liveTurns.value[conversationId]
        val sameTurn = when (state) {
            TurnEventState.Idle -> false
            is TurnEventState.Active -> state.turnId == null || turnId == null || turnId == state.turnId
            null -> current?.isRunning == true &&
                (turnId == null || current.turnId == "turn_live" || current.turnId == turnId)
        }
        if (!sameTurn && current != null) clearLiveTurn(conversationId)
        if (turnId != null && sameTurn) bindLiveTurnIdentity(conversationId, turnId)
        val next = if (sameTurn && state is TurnEventState.Active) {
            state.copy(turnId = turnId ?: state.turnId)
        } else {
            TurnEventState.Active(turnId)
        }
        recordTurnState(conversationId, next)
        updateLiveTurn(conversationId, next.turnId) { it.copy(isRunning = true) }
    }

    private fun bindLiveTurnIdentity(conversationId: String, turnId: String) {
        val current = _liveTurns.value[conversationId] ?: return
        if (current.turnId != "turn_live" || !current.isRunning) return
        _liveTurns.value = _liveTurns.value + (conversationId to current.copy(turnId = turnId))
        liveTurnTextReconciliations[conversationId]?.let { reconciliation ->
            if (reconciliation.turnId == "turn_live") reconciliation.turnId = turnId
        }
    }

    private fun clearLiveTurn(conversationId: String) {
        liveTurnTextReconciliations.remove(conversationId)
        if (conversationId in _liveTurns.value) {
            _liveTurns.value = _liveTurns.value - conversationId
        }
    }

    private fun setConversationRunningFlag(conversationId: String, running: Boolean) {
        val offline = openStoreOrNull() ?: return
        val existing = readCachedConversations()
        val idx = existing.indexOfFirst { it.id == conversationId }
        if (idx < 0 || existing[idx].running == running) return
        val next = existing.toMutableList()
        next[idx] = next[idx].copy(running = running)
        offline.putJson(CONVERSATIONS_TABLE, CONVERSATIONS_ROW, ListSerializer(ConversationSummary.serializer()), next)
    }

    private fun openStoreOrNull(): ConnectionOfflineStore? =
        runCatching { store.openOfflineStore(connectionId) }.getOrNull()

    /** Reads what an operation answers; a thing the server no longer has (`api-not-found`) is null, nothing else is. */
    private suspend fun <T> fetch(transport: ApiTransport, path: String, serializer: kotlinx.serialization.KSerializer<T>): T? {
        val res = transport.send(TransportRequest(method = "GET", path = path, headers = mapOf("Accept" to "application/json")))
        val envelope = ApiErrorEnvelope.inBody(res.body)
        if (res.statusCode == 404 && envelope?.code == "api-not-found") return null
        throwIfError(res.statusCode, res.body)
        return decode(serializer, res.body)
    }

    private fun <T> decode(serializer: kotlinx.serialization.KSerializer<T>, body: ByteArray): T =
        LumenBoxJson.default.decodeFromString(serializer, body.toString(StandardCharsets.UTF_8))

    private fun throwIfError(statusCode: Int, body: ByteArray) {
        if (statusCode in 200..299) return
        ApiErrorEnvelope.inBody(body)?.let { throw ApiEnvelopeException(statusCode, it) }
        throw HttpStatusException(statusCode, "API call failed with HTTP $statusCode")
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun urlEncodePath(segment: String): String =
        URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")
}
