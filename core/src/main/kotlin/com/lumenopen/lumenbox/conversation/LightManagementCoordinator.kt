package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import com.lumenopen.lumenbox.generated.models.AgentPage
import com.lumenopen.lumenbox.generated.models.Meta
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.SendTrace
import com.lumenopen.lumenbox.transport.TransportRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.UUID

@Serializable
data class StarterTemplateSummary(
    val id: String,
    val title: String,
    val summary: String? = null,
    val promptTemplate: String,
    val recommendedAgentId: String? = null,
    val category: String? = null,
)

@Serializable
data class SlashSkillSummary(
    val name: String,
    val summary: String? = null,
    val argumentHint: String? = null,
    val slug: String? = null,
    val useText: String? = null,
)

@Serializable
private data class AgentSkillSnapshot(val languageTag: String, val skills: List<SlashSkillSummary>)

@Serializable
private data class HeldBoxList(val items: List<HeldBox>)

@Serializable
private data class HeldBox(val id: String)

@Serializable
data class RoutineItemSummary(
    val id: String,
    val name: String,
    val agentId: String? = null,
    val agentName: String? = null,
    val schedule: String,
    val enabled: Boolean,
    val hold: RoutineHold? = null,
    val nextRunAt: String? = null,
    val lastRunAt: String? = null,
    val lastStatus: String? = null,
    val spendGuardPaused: Boolean = false,
    val spendGuardReason: String? = null,
)

enum class ComposerLexicalTriggerKind {
    AGENT_MENTION,
    SLASH_SKILL,
}

data class ComposerLexicalTrigger(
    val kind: ComposerLexicalTriggerKind,
    val query: String,
    val replaceStartIndex: Int,
    val replaceEndIndex: Int,
)

/**
 * Pure deterministic lexical trigger parser for `@Agent` mentions and `/` skill invocations
 * inside the mobile message composer (`INV-2270`).
 */
object ComposerLexicalTriggerParser {

    /**
     * Inspects [text] at [cursorIndex] (defaults to `text.length`) and returns an active
     * `@mention` or `/skill` trigger token if the cursor is currently positioned inside one.
     *
     * Rules:
     * - `/` skill trigger only activates at the start of the composer (ignoring leading spaces)
     *   so URLs like `https://example.com/foo` or file paths never false-trigger the skill drawer.
     * - `@` mention trigger activates at start-of-input or after whitespace / punctuation,
     *   avoiding email addresses (`alice@example.com` where `@` is preceded by an identifier char).
     */
    fun detect(text: String, cursorIndex: Int = text.length): ComposerLexicalTrigger? {
        if (text.isEmpty()) return null
        val clampedCursor = cursorIndex.coerceIn(0, text.length)
        val prefix = text.substring(0, clampedCursor)

        // 1. Check leading `/` slash command token
        val leadingTrimStart = prefix.indexOfFirst { !it.isWhitespace() }
        if (leadingTrimStart >= 0 && prefix[leadingTrimStart] == '/') {
            val afterSlash = prefix.substring(leadingTrimStart + 1)
            if (afterSlash.none { it.isWhitespace() }) {
                return ComposerLexicalTrigger(
                    kind = ComposerLexicalTriggerKind.SLASH_SKILL,
                    query = afterSlash,
                    replaceStartIndex = leadingTrimStart,
                    replaceEndIndex = clampedCursor,
                )
            }
        }

        // 2. Scan backwards from cursor for `@` mention token
        var scan = clampedCursor - 1
        while (scan >= 0) {
            val ch = prefix[scan]
            if (ch.isWhitespace()) break
            if (ch == '@') {
                val prevChar = if (scan > 0) prefix[scan - 1] else null
                val validBoundary = prevChar == null || prevChar.isWhitespace() || prevChar in listOf('(', '[', '（', '，', ',')
                if (!validBoundary) return null
                val mentionQuery = prefix.substring(scan + 1, clampedCursor)
                return ComposerLexicalTrigger(
                    kind = ComposerLexicalTriggerKind.AGENT_MENTION,
                    query = mentionQuery,
                    replaceStartIndex = scan,
                    replaceEndIndex = clampedCursor,
                )
            }
            scan -= 1
        }
        return null
    }

    /**
     * Replaces [trigger] inside [originalText] with `@<agentHandle> ` and returns `(updatedText, newCursor)`.
     */
    fun applyAgentMention(
        originalText: String,
        trigger: ComposerLexicalTrigger,
        agentNameOrId: String,
    ): Pair<String, Int> {
        val cleanToken = agentNameOrId.trim().replace(' ', '_')
        val insertion = "@$cleanToken "
        val updated = buildString {
            append(originalText.substring(0, trigger.replaceStartIndex))
            append(insertion)
            append(originalText.substring(trigger.replaceEndIndex))
        }
        return updated to (trigger.replaceStartIndex + insertion.length)
    }

    /**
     * Replaces [trigger] with the host's skill text, or the legacy slash command.
     */
    fun applySlashSkill(
        originalText: String,
        trigger: ComposerLexicalTrigger,
        skill: SlashSkillSummary,
    ): Pair<String, Int> {
        val cleanSkill = skill.name.trim().removePrefix("/")
        val hintSuffix = skill.argumentHint?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it " } ?: ""
        val insertion = skill.useText?.takeIf { it.isNotBlank() } ?: "/$cleanSkill $hintSuffix"
        val updated = buildString {
            append(originalText.substring(0, trigger.replaceStartIndex))
            append(insertion)
            append(originalText.substring(trigger.replaceEndIndex))
        }
        return updated to (trigger.replaceStartIndex + insertion.length)
    }

    fun filterAgents(agents: List<AgentDesktopSummary>, query: String): List<AgentDesktopSummary> {
        val needle = query.trim()
        if (needle.isEmpty()) return agents
        return agents.filter {
            it.name.contains(needle, ignoreCase = true) ||
                it.id.contains(needle, ignoreCase = true) ||
                (it.title?.contains(needle, ignoreCase = true) == true)
        }
    }

    fun filterSkills(skills: List<SlashSkillSummary>, query: String): List<SlashSkillSummary> {
        val needle = query.trim().removePrefix("/")
        if (needle.isEmpty()) return skills
        return skills.filter {
            it.name.contains(needle, ignoreCase = true) ||
                (it.slug?.contains(needle, ignoreCase = true) == true) ||
                (it.summary?.contains(needle, ignoreCase = true) == true)
        }
    }
}

/**
 * The starter templates built into core (`INV-2270`), shown on empty/new conversations when the
 * server has not yet exposed custom templates or returned an empty list. Core keeps only the id
 * (`INV-2764`): the title, the summary, the prompt and the category are the app's words, from its
 * resources by id. A template a server added keeps the words the server gave it.
 */
enum class StarterTemplateId(val raw: String) {
    DAILY_BRIEF("tpl_daily_brief"),
    CODE_DIAGNOSE("tpl_code_diagnose"),
    DOC_DIGEST("tpl_doc_digest"),
    ;

    companion object {
        /** The built-in template with this id, or null when the id is a server template's. */
        fun fromId(id: String): StarterTemplateId? = entries.firstOrNull { it.raw == id }
    }
}

object DefaultStarterTemplates {
    val ids: List<StarterTemplateId> = StarterTemplateId.entries.toList()

    val items: List<StarterTemplateSummary> = ids.map { id ->
        StarterTemplateSummary(
            id = id.raw,
            title = "",
            summary = null,
            promptTemplate = "",
            category = null,
        )
    }
}

@Serializable
enum class ConversationStartMode {
    UNAVAILABLE,
    CREATE,
    SEND_TO_AGENT,
}

@Serializable
private data class PendingCreateConversationRecord(
    val idempotencyKey: String,
    val clientConversationKey: String,
    val localPlaceholderConversationId: String,
    val title: String?,
    val primaryAgentId: String,
    val primaryAgentName: String?,
    val participantAgentIds: List<String> = emptyList(),
    val templateId: String? = null,
    val initialText: String? = null,
    val createdAt: String,
    val mode: ConversationStartMode = ConversationStartMode.CREATE,
    val autoRetry: Boolean = true,
    val trace: SendTrace? = null,
)

data class UndeliveredConversation(val key: String, val text: String)

/**
 * Why a light-management step (conversation creation, routine switches) failed, as a kind
 * (`INV-2764`): the words a person reads the app supplies from its resources.
 */
enum class LightManagementProblem {
    /** No primary agent was chosen for the conversation. */
    PRIMARY_AGENT_REQUIRED,

    FIRST_MESSAGE_REQUIRED,

    /** The installation's server cannot create conversations. */
    CONVERSATION_CREATION_UNSUPPORTED,

    /** The conversation draft was staged but not delivered. */
    CONVERSATION_CREATION_UNDELIVERED,

    /** The routine is not among what is kept. */
    ROUTINE_NOT_FOUND,

    /** Offline: the routine's switch could not reach the server and was rolled back. */
    ROUTINE_TOGGLE_OFFLINE,
}

/**
 * Carries [reason] and nothing else a person reads; `message` stays short English for logs and
 * tests. It keeps `IllegalStateException`, the type these refusals threw before. Open only for
 * the two named refusals below, whose class names the app and the tests already know.
 */
open class LightManagementException(
    val reason: LightManagementProblem,
    val argument: String? = null,
) : IllegalStateException("light-management: ${reason.name}${argument?.let { " ($it)" }.orEmpty()}")

class ConversationCreationUnavailable :
    LightManagementException(LightManagementProblem.CONVERSATION_CREATION_UNSUPPORTED)

class ConversationCreationUndelivered :
    LightManagementException(LightManagementProblem.CONVERSATION_CREATION_UNDELIVERED)

/**
 * The opening was not to be made where the installation would make it — the caller was told the
 * mode under the lock, from the one reading that picks the way. Nothing was written, nothing asked.
 */
class ConversationOpeningNotAccepted :
    IllegalStateException("conversation-opening: not accepted for where it would go")

/**
 * Mobile Light-Management Coordinator (`INV-2270`):
 * - `GET /api/v1/agents`: Roster of single/multi-`@Agent` collaborators with busy/idle & desktop badges.
 * - `POST /api/v1/conversations`: Idempotent single/multi-Agent conversation creation with offline queue fallback.
 * - `GET /api/v1/templates` & `GET /api/v1/skills`: Starter templates & searchable `/` skill directory (fail-soft on `404` for older hosts).
 * - `GET /api/v1/routines` & `PATCH /api/v1/routines/{id}`: Routine list + optimistic one-tap pause/resume (`enabled`) with automatic rollback on failure.
 */
class LightManagementCoordinator(
    private val connectionId: String,
    private val store: InstallationStore,
    private val transportProvider: () -> ApiTransport?,
    private val clock: () -> Instant = { Instant.now() },
) {
    companion object {
        fun newConversationKey(): String = "cconv_${UUID.randomUUID()}"

        private const val AGENTS_TABLE = "agentsSnapshot"
        private const val AGENTS_ROW = "items"
        private const val TEMPLATES_TABLE = "starterTemplatesSnapshot"
        private const val TEMPLATES_ROW = "items"
        private const val SKILLS_TABLE = "agentSlashSkillsSnapshot"
        private const val ROUTINES_TABLE = "routinesSnapshot"
        private const val ROUTINES_ROW = "items"
        private const val CONVERSATIONS_TABLE = "conversationsSnapshot"
        private const val CONVERSATIONS_ROW = "items"
        private const val MESSAGES_TABLE = "conversationMessages"
        internal const val PENDING_CREATE_CONV_TABLE = "pendingCreateConversations"
        private const val CREATE_SUPPORT_TABLE = "conversationCreationSupport"
        private const val CREATE_SUPPORT_ROW = "supported"
        private const val SIDECHAT_SUPPORT_ROW = "startSidechat"
    }

    private val mutex = Mutex()

    // ---- Cached Readers ----

    fun readCachedAgents(): List<AgentDesktopSummary> =
        openStoreOrNull()?.getJson(
            AGENTS_TABLE,
            AGENTS_ROW,
            ListSerializer(AgentDesktopSummary.serializer()),
        ).orEmpty()

    fun readCachedTemplates(): List<StarterTemplateSummary> {
        val cached = openStoreOrNull()?.getJson(
            TEMPLATES_TABLE,
            TEMPLATES_ROW,
            ListSerializer(StarterTemplateSummary.serializer()),
        ).orEmpty()
        return cached.ifEmpty { DefaultStarterTemplates.items }
    }

    fun readCachedSkills(agentId: String, languageTag: String): List<SlashSkillSummary> =
        openStoreOrNull()?.getJson(
            SKILLS_TABLE,
            agentId,
            AgentSkillSnapshot.serializer(),
        )?.takeIf { it.languageTag == languageTag }?.skills.orEmpty()

    fun readCachedRoutines(): List<RoutineItemSummary> =
        openStoreOrNull()?.getJson(
            ROUTINES_TABLE,
            ROUTINES_ROW,
            ListSerializer(RoutineItemSummary.serializer()),
        ).orEmpty()

    fun pendingCreateConversationCount(): Int =
        openStoreOrNull()?.rowKeys(PENDING_CREATE_CONV_TABLE)?.size ?: 0

    fun hasAutomaticallyRetriableConversationDrafts(): Boolean {
        val offline = openStoreOrNull() ?: return false
        val mode = conversationStartMode()
        return offline.rowKeys(PENDING_CREATE_CONV_TABLE).any { key ->
            val record = offline.getJson(PENDING_CREATE_CONV_TABLE, key, PendingCreateConversationRecord.serializer())
            record != null && record.mode == mode && record.autoRetry
        }
    }

    fun conversationStartMode(): ConversationStartMode = when (
        openStoreOrNull()?.get(CREATE_SUPPORT_TABLE, CREATE_SUPPORT_ROW)?.firstOrNull()?.toInt()
    ) {
        1 -> ConversationStartMode.CREATE
        2 -> ConversationStartMode.SEND_TO_AGENT
        else -> ConversationStartMode.UNAVAILABLE
    }

    fun canStartSidechat(): Boolean =
        openStoreOrNull()?.get(CREATE_SUPPORT_TABLE, SIDECHAT_SUPPORT_ROW)?.firstOrNull()?.toInt() == 1

    fun canCreateConversation(): Boolean = conversationStartMode() != ConversationStartMode.UNAVAILABLE

    suspend fun refreshConversationCreationSupport(): Boolean = mutex.withLock {
        val transport = transportProvider() ?: return@withLock canCreateConversation()
        val response = transport.send(TransportRequest("GET", "/api/v1/meta"))
        throwIfError(response.statusCode, response.body)
        val meta = LumenBoxJson.default.decodeFromString(Meta.serializer(), String(response.body, StandardCharsets.UTF_8))
        val capabilities = meta.capabilities + meta.preview
        val mode: Byte = when {
            "startConversation" in capabilities -> 2
            "createConversation" in capabilities -> 1
            else -> 0
        }
        val offline = store.openOfflineStore(connectionId)
        offline.put(CREATE_SUPPORT_TABLE, CREATE_SUPPORT_ROW, byteArrayOf(mode))
        offline.put(CREATE_SUPPORT_TABLE, SIDECHAT_SUPPORT_ROW, byteArrayOf(if ("startSidechat" in capabilities) 1 else 0))
        mode != 0.toByte()
    }

    // The background worker and the directory use separate coordinators over one connection.
    val conversationDeliveryRevision: StateFlow<Long>?
        get() = openStoreOrNull()?.conversationDeliveryRevision

    fun undeliveredConversations(): List<UndeliveredConversation> {
        val offline = openStoreOrNull() ?: return emptyList()
        return offline.rowKeys(PENDING_CREATE_CONV_TABLE).mapNotNull { key ->
            offline.getJson(PENDING_CREATE_CONV_TABLE, key, PendingCreateConversationRecord.serializer())
        }.sortedByDescending { Instant.parse(it.createdAt) }.map {
            UndeliveredConversation(it.clientConversationKey, it.title ?: it.initialText ?: it.primaryAgentName ?: it.primaryAgentId)
        }
    }

    suspend fun deleteUndeliveredConversation(key: String) = mutex.withLock {
        val offline = store.openOfflineStore(connectionId)
        val record = offline.getJson(PENDING_CREATE_CONV_TABLE, key, PendingCreateConversationRecord.serializer())
            ?: return@withLock
        offline.deleteRow(PENDING_CREATE_CONV_TABLE, key)
        store.onDelivery(key, false)
        ConversationAndBoardCoordinator.discardLegacyPendingMessages(offline, record.localPlaceholderConversationId)
        clearLegacyPlaceholder(offline, record.localPlaceholderConversationId)
    }

    suspend fun retryUndeliveredConversation(
        key: String,
        onRetryPrompt: (String) -> Unit = {},
        onOpeningMessage: (CommittedMessage) -> Unit = {},
    ): ConversationSummary? = mutex.withLock {
        val offline = store.openOfflineStore(connectionId)
        val record = offline.getJson(PENDING_CREATE_CONV_TABLE, key, PendingCreateConversationRecord.serializer())
            ?: return@withLock null
        if (record.mode != conversationStartMode()) throw ConversationCreationUnavailable()
        if (!record.initialText.isNullOrBlank()) onRetryPrompt(record.primaryAgentId)
        deliverPendingConversationRecord(offline, record, onOpeningMessage) ?: throw ConversationCreationUndelivered()
    }

    // ---- 1. Agents Roster (`GET /api/v1/agents`) ----

    /** What is cached when the whole list could not be read, and nothing else (`INV-2760`). */
    suspend fun refreshAgents(): List<AgentDesktopSummary> = readAllAgents() ?: readCachedAgents()

    /**
     * Every agent of the installation, page by page (`INV-2760`), and what was read is kept as
     * the whole roster. `null` when the whole was not read — this phone holds no transport, or
     * the list runs past [maxPages] — so that a roster is never replaced by half of one; the
     * installation's own error is thrown, as any read's is.
     */
    suspend fun readAllAgents(limit: Int = 50, maxPages: Int = 10): List<AgentDesktopSummary>? {
        val transport = transportProvider() ?: return null
        val agents = ArrayList<AgentDesktopSummary>()
        var cursor: String? = null
        var pages = 0
        while (true) {
            pages += 1
            val query = buildList {
                add("limit=${limit.coerceIn(1, 100)}")
                if (!cursor.isNullOrBlank()) add("cursor=${urlEncode(cursor)}")
            }.joinToString("&")
            val res = transport.send(
                TransportRequest(
                    method = "GET",
                    path = "/api/v1/agents?$query",
                    headers = mapOf("Accept" to "application/json"),
                )
            )
            throwIfError(res.statusCode, res.body)

            val page = LumenBoxJson.default.decodeFromString(
                AgentPage.serializer(),
                String(res.body, StandardCharsets.UTF_8),
            )
            agents += page.items.map {
                AgentDesktopSummary(
                    id = it.id,
                    name = it.name,
                    title = it.title,
                    status = it.status,
                    // Not said: the roster shows the agent, and whether it has a desktop is
                    // found out when a ticket is asked for — as the desktop viewer reads it.
                    hasDesktop = it.hasDesktop ?: true,
                    teams = it.teams,
                    boxId = it.boxId,
                )
            }
            cursor = page.nextCursor?.takeIf { it.isNotBlank() } ?: break
            if (pages >= maxPages) return null
        }
        store.openOfflineStore(connectionId).putJson(
            AGENTS_TABLE,
            AGENTS_ROW,
            ListSerializer(AgentDesktopSummary.serializer()),
            agents,
        )
        return agents
    }

    /** The organisation's caller-held boxes, not all boxes the caller can enter. Not cached. */
    suspend fun readHeldBoxIds(): Set<String> {
        val transport = transportProvider() ?: return emptySet()
        val res = transport.send(TransportRequest("GET", "/api/v1/boxes", headers = mapOf("Accept" to "application/json")))
        throwIfError(res.statusCode, res.body)
        val page = LumenBoxJson.default.decodeFromString(HeldBoxList.serializer(), res.body.toString(StandardCharsets.UTF_8))
        return page.items.mapNotNullTo(mutableSetOf()) { it.id.takeIf(String::isNotBlank) }
    }

    // ---- 2. Starter Templates & Slash Skills (`GET /api/v1/templates`, `GET /api/v1/skills`) ----

    suspend fun refreshTemplates(): List<StarterTemplateSummary> {
        val transport = transportProvider() ?: return readCachedTemplates()
        val res = transport.send(
            TransportRequest(
                method = "GET",
                path = "/api/v1/templates",
                headers = mapOf("Accept" to "application/json"),
            )
        )
        // Older servers before INV-2264 may return 404/501 — fall back cleanly to cached or built-in templates!
        if (res.statusCode == 404 || res.statusCode == 501) {
            return readCachedTemplates()
        }
        throwIfError(res.statusCode, res.body)

        val page = LumenBoxJson.default.decodeFromString(
            PlannedTemplatePage.serializer(),
            String(res.body, StandardCharsets.UTF_8),
        )
        val templates = page.items.map { it.toDomain() }
        if (templates.isNotEmpty()) {
            store.openOfflineStore(connectionId).putJson(
                TEMPLATES_TABLE,
                TEMPLATES_ROW,
                ListSerializer(StarterTemplateSummary.serializer()),
                templates,
            )
        }
        return templates.ifEmpty { DefaultStarterTemplates.items }
    }

    suspend fun refreshSkills(agentId: String, languageTag: String): List<SlashSkillSummary> {
        val transport = transportProvider() ?: return readCachedSkills(agentId, languageTag)
        val res = transport.send(
            TransportRequest(
                method = "GET",
                path = "/api/v1/skills?agentId=${urlEncode(agentId)}",
                headers = mapOf("Accept" to "application/json", "Accept-Language" to languageTag),
            )
        )
        if (res.statusCode == 403 || res.statusCode == 404 || res.statusCode == 501) {
            store.openOfflineStore(connectionId).deleteRow(SKILLS_TABLE, agentId)
        }
        throwIfError(res.statusCode, res.body)

        val page = LumenBoxJson.default.decodeFromString(
            PlannedSkillPage.serializer(),
            String(res.body, StandardCharsets.UTF_8),
        )
        val skills = page.items.map { it.toDomain() }
        store.openOfflineStore(connectionId).putJson(
            SKILLS_TABLE,
            agentId,
            AgentSkillSnapshot.serializer(),
            AgentSkillSnapshot(languageTag, skills),
        )
        return skills
    }

    // ---- 3. Idempotent Single/Multi-Agent Conversation Creation (`POST /api/v1/conversations`) ----

    /**
     * Creates a conversation with primary [primaryAgentId] and optional [participantAgentIds]
     * (`@Agent` multi-agent group), [templateId], and [initialText].
     *
     * Uses a stable `Idempotency-Key` + `clientConversationKey` so network retries never create
     * duplicate conversations, keeping undelivered drafts separate from real conversations.
     *
     * [openingIsAccepted] is asked, under the lock, with the one reading of the start mode that picks
     * the way the conversation is opened: a caller that has to say of the place first — a share to an
     * organisation's agent (`INV-2901`) — decides on the mode that is acted on, and not on one read
     * before it. Not accepted: [ConversationOpeningNotAccepted], and nothing was written.
     *
     * The record of the opening is what the outbox's worker goes by, and it is put in before anything
     * is asked of the installation. Should writing it fail, the store holds nothing of it — a row is
     * put in only once its table is written out — so nothing waits that was not saved, and the worker
     * finds nothing to open a conversation by.
     */
    suspend fun createConversation(
        primaryAgentId: String,
        primaryAgentName: String? = null,
        participantAgentIds: List<String> = emptyList(),
        title: String? = null,
        templateId: String? = null,
        initialText: String? = null,
        explicitClientConversationKey: String? = null,
        onOpeningMessage: (CommittedMessage) -> Unit = {},
        openingIsAccepted: (ConversationStartMode) -> Boolean = { true },
    ): ConversationSummary = mutex.withLock {
        if (primaryAgentId.isBlank()) {
            throw LightManagementException(LightManagementProblem.PRIMARY_AGENT_REQUIRED)
        }
        val mode = conversationStartMode()
        if (mode == ConversationStartMode.UNAVAILABLE) throw ConversationCreationUnavailable()
        if (!openingIsAccepted(mode)) throw ConversationOpeningNotAccepted()
        val distinctParticipants = (listOf(primaryAgentId) + participantAgentIds)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (mode == ConversationStartMode.SEND_TO_AGENT) {
            if (initialText.isNullOrBlank()) throw LightManagementException(LightManagementProblem.FIRST_MESSAGE_REQUIRED)
            if (distinctParticipants.size != 1 || !title.isNullOrBlank() || !templateId.isNullOrBlank()) {
                throw ConversationCreationUnavailable()
            }
        }

        val clientKey = explicitClientConversationKey?.takeIf { it.isNotBlank() }
            ?: newConversationKey()
        val nowIso = clock().toString()
        val offline = store.openOfflineStore(connectionId)

        // Reuse existing queued record if caller retries with the same explicitClientConversationKey
        val existingPending = offline.getJson(
            PENDING_CREATE_CONV_TABLE,
            clientKey,
            PendingCreateConversationRecord.serializer(),
        )
        if (existingPending != null && existingPending.mode != mode) throw ConversationCreationUnavailable()
        val idempotencyKey = existingPending?.idempotencyKey ?: UUID.randomUUID().toString()
        val localPlaceholderId = existingPending?.localPlaceholderConversationId ?: "$LEGACY_CONVERSATION_PREFIX$clientKey"

        val record = existingPending ?: PendingCreateConversationRecord(
            idempotencyKey = idempotencyKey,
            clientConversationKey = clientKey,
            localPlaceholderConversationId = localPlaceholderId,
            trace = if (initialText.isNullOrBlank()) null else store.sendTracing?.begin(),
            title = title?.trim()?.takeIf { it.isNotEmpty() },
            primaryAgentId = primaryAgentId,
            primaryAgentName = primaryAgentName,
            participantAgentIds = distinctParticipants,
            templateId = templateId?.takeIf { it.isNotBlank() },
            initialText = initialText?.trim()?.takeIf { it.isNotEmpty() },
            createdAt = nowIso,
            mode = mode,
        )
        offline.putJson(PENDING_CREATE_CONV_TABLE, clientKey, PendingCreateConversationRecord.serializer(), record)

        deliverPendingConversationRecord(offline, record, onOpeningMessage) ?: throw ConversationCreationUndelivered()
    }

    /**
     * Replays any offline-staged conversation creations with their original `Idempotency-Key`s.
     */
    suspend fun flushPendingConversationCreations(): List<ConversationSummary> = mutex.withLock {
        val offline = store.openOfflineStore(connectionId)
        val keys = offline.rowKeys(PENDING_CREATE_CONV_TABLE)
        val created = mutableListOf<ConversationSummary>()
        for (key in keys) {
            val rec = offline.getJson(PENDING_CREATE_CONV_TABLE, key, PendingCreateConversationRecord.serializer())
                ?: continue
            if (rec.mode != conversationStartMode() || !rec.autoRetry) continue
            val res = try {
                deliverPendingConversationRecord(offline, rec)
            } catch (_: ConversationCreationUnavailable) {
                break
            } catch (err: ApiEnvelopeException) {
                if (rec.mode != ConversationStartMode.SEND_TO_AGENT || err.envelope.isAccessRemoved ||
                    offline.getJson(PENDING_CREATE_CONV_TABLE, key, PendingCreateConversationRecord.serializer())?.autoRetry != false
                ) throw err
                continue
            }
            if (res != null) created.add(res)
            else if (offline.containsRow(PENDING_CREATE_CONV_TABLE, key)) break
        }
        created
    }

    private suspend fun deliverPendingConversationRecord(
        offline: com.lumenopen.lumenbox.storage.ConnectionOfflineStore,
        record: PendingCreateConversationRecord,
        onOpeningMessage: (CommittedMessage) -> Unit = {},
    ): ConversationSummary? {
        val transport = transportProvider() ?: return null
        val startsInMain = record.mode == ConversationStartMode.SEND_TO_AGENT
        val body = if (startsInMain) {
            LumenBoxJson.default.encodeToString(
                StartConversationRequest.serializer(),
                StartConversationRequest(record.idempotencyKey, record.primaryAgentId, requireNotNull(record.initialText)),
            )
        } else {
            LumenBoxJson.default.encodeToString(
                PlannedCreateConversationRequest.serializer(),
                PlannedCreateConversationRequest(
                    clientConversationKey = record.clientConversationKey,
                    title = record.title ?: "",
                    agentId = record.primaryAgentId,
                    participantAgentIds = record.participantAgentIds.takeIf { it.size > 1 },
                    templateId = record.templateId,
                    initialText = record.initialText,
                ),
            )
        }

        val res = try {
            if (!offline.containsRow(PENDING_CREATE_CONV_TABLE, record.clientConversationKey)) return null
            transport.send(
                TransportRequest(
                    method = "POST",
                    path = PlannedOperations.CREATE_CONVERSATION,
                    headers = mapOf(
                        "Content-Type" to "application/json",
                        "Accept" to "application/json",
                    ),
                    body = body.toByteArray(StandardCharsets.UTF_8),
                    idempotencyKey = record.idempotencyKey,
                    sendTrace = store.sendTracing?.header(record.trace),
                )
            )
        } catch (err: Throwable) {
            if (err is CancellationException || err is ApiEnvelopeException && err.envelope.isAccessRemoved) throw err
            return null
        }

        if (res.statusCode in 400..499 && res.statusCode !in setOf(408, 425, 429)) {
            store.onDelivery(record.clientConversationKey, false)
        }
        if (res.statusCode == 401) {
            throwIfError(res.statusCode, res.body)
        }
        if (res.statusCode == 405 || (res.statusCode == 404 && !startsInMain)) {
            offline.put(CREATE_SUPPORT_TABLE, CREATE_SUPPORT_ROW, byteArrayOf(0))
            throw ConversationCreationUnavailable()
        }
        if (startsInMain) when (res.statusCode) {
            429, in 500..599 -> return null
            400, 403, 404, 409 -> offline.putJsonIfPresent(
                PENDING_CREATE_CONV_TABLE, record.clientConversationKey,
                PendingCreateConversationRecord.serializer(), record.copy(autoRetry = false),
            )
        }
        throwIfError(res.statusCode, res.body)

        val response = String(res.body, StandardCharsets.UTF_8)
        val (serverSummary, initialMessage) = if (startsInMain) {
            val parsed = LumenBoxJson.default.decodeFromString(StartConversationResponse.serializer(), response)
            parsed.conversation.toDomain() to CommittedMessage(
                id = parsed.sent.messageId,
                conversationId = parsed.conversation.id,
                clientMessageId = parsed.sent.clientMessageId,
                role = messageRoleFor("person"),
                text = requireNotNull(record.initialText),
                createdAt = parsed.sent.acceptedAt.isoInstant(),
                kind = "person",
            )
        } else {
            val parsed = LumenBoxJson.default.decodeFromString(PlannedCreateConversationResponse.serializer(), response)
            val conversation = parsed.conversation
            ConversationSummary(
                id = conversation.id,
                title = conversation.title,
                agentId = conversation.agentId,
                agentName = conversation.agentName ?: record.primaryAgentName,
                updatedAt = conversation.updatedAt,
                running = conversation.running ?: false,
            ) to parsed.initialMessage?.let { wireMsg ->
                CommittedMessage(
                    id = wireMsg.id,
                    conversationId = wireMsg.conversationId,
                    clientMessageId = wireMsg.clientMessageId,
                    role = messageRoleFor(if (wireMsg.role == "user") "person" else "agent"),
                    text = wireMsg.text,
                    createdAt = wireMsg.createdAt ?: EARLIEST_INSTANT,
                    pendingSend = false,
                )
            }
        }
        val messagesSerializer = ListSerializer(CommittedMessage.serializer())
        val existingMessages = offline.getJson(MESSAGES_TABLE, serverSummary.id, messagesSerializer).orEmpty()
        val followUps = ConversationAndBoardCoordinator.migrateLegacyPendingMessages(
            offline, record.localPlaceholderConversationId, serverSummary.id,
        )
        val missingInitialMessage = initialMessage?.takeUnless { first ->
            startsInMain && existingMessages.any { first.id in it.sentIds }
        }
        val messages = (existingMessages + listOfNotNull(missingInitialMessage) + followUps)
            .distinctBy { it.id }
            .sortedWith(compareBy<CommittedMessage> { it.createdAt }.thenBy { it.id })
        if (messages.isNotEmpty()) offline.putJson(MESSAGES_TABLE, serverSummary.id, messagesSerializer, messages)
        upsertConversationInCache(offline, serverSummary)
        clearLegacyPlaceholder(offline, record.localPlaceholderConversationId)

        offline.deleteRow(PENDING_CREATE_CONV_TABLE, record.clientConversationKey)
        offline.conversationDeliveryRevision.update { it + 1 }
        store.onDelivery(record.clientConversationKey, true)
        initialMessage?.let(onOpeningMessage)
        return serverSummary
    }

    private fun clearLegacyPlaceholder(
        offline: com.lumenopen.lumenbox.storage.ConnectionOfflineStore,
        localPlaceholderConversationId: String,
    ) {
        if (offline.get(MESSAGES_TABLE, localPlaceholderConversationId) != null) {
            offline.deleteRow(MESSAGES_TABLE, localPlaceholderConversationId)
        }
        removeConversationFromCache(offline, localPlaceholderConversationId)
    }

    /**
     * Takes back what was made to wait under a conversation's local name (`INV-2276`): the
     * conversation will not be opened after all, and nothing else would move it to a real one.
     */
    suspend fun takeBackWhatWaitsUnder(localPlaceholderConversationId: String) = mutex.withLock {
        val offline = store.openOfflineStore(connectionId)
        ConversationAndBoardCoordinator.discardLegacyPendingMessages(offline, localPlaceholderConversationId)
        clearLegacyPlaceholder(offline, localPlaceholderConversationId)
    }

    // ---- 4. Routines Light Management (`GET /api/v1/routines`, `PATCH /api/v1/routines/{id}`) ----

    suspend fun refreshRoutines(): List<RoutineItemSummary> {
        val transport = transportProvider() ?: return readCachedRoutines()
        val res = transport.send(
            TransportRequest(
                method = "GET",
                path = "/api/v1/routines",
                headers = mapOf("Accept" to "application/json"),
            )
        )
        if (res.statusCode == 404 || res.statusCode == 501) {
            return readCachedRoutines()
        }
        throwIfError(res.statusCode, res.body)

        val page = LumenBoxJson.default.decodeFromString(
            PlannedRoutinePage.serializer(),
            String(res.body, StandardCharsets.UTF_8),
        )
        val offline = store.openOfflineStore(connectionId)
        val items = page.items.map { it.toDomain() }
        offline.putJson(
            ROUTINES_TABLE,
            ROUTINES_ROW,
            ListSerializer(RoutineItemSummary.serializer()),
            items,
        )
        return items
    }

    /**
     * Optimistically updates `enabled` (pause/resume) on [routineId] in the local
     * encrypted store, sends `PATCH /api/v1/routines/{id}`, and **automatically rolls back** to
     * the exact pre-mutation snapshot if the server rejects or fails the request (`INV-2270`).
     */
    suspend fun setRoutinePatchOptimistic(
        routineId: String,
        enabled: Boolean,
        onOptimisticApplied: (List<RoutineItemSummary>) -> Unit = {},
    ): List<RoutineItemSummary> = mutex.withLock {
        val offline = store.openOfflineStore(connectionId)
        val snapshotBefore = readCachedRoutines()
        val idx = snapshotBefore.indexOfFirst { it.id == routineId }
        if (idx < 0) {
            throw LightManagementException(LightManagementProblem.ROUTINE_NOT_FOUND, argument = routineId)
        }

        val previousItem = snapshotBefore[idx]
        val optimisticItem = previousItem.copy(
            enabled = enabled,
        )
        val optimisticList = snapshotBefore.toMutableList().apply { set(idx, optimisticItem) }
        offline.putJson(
            ROUTINES_TABLE,
            ROUTINES_ROW,
            ListSerializer(RoutineItemSummary.serializer()),
            optimisticList,
        )
        onOptimisticApplied(optimisticList)

        val transport = transportProvider()
        if (transport == null) {
            // Roll back immediately when offline because Routine toggles require live host acknowledgement
            offline.putJson(
                ROUTINES_TABLE,
                ROUTINES_ROW,
                ListSerializer(RoutineItemSummary.serializer()),
                snapshotBefore,
            )
            throw LightManagementException(LightManagementProblem.ROUTINE_TOGGLE_OFFLINE)
        }

        try {
            val req = PlannedPatchRoutineRequest(
                enabled = enabled,
            )
            val bodyBytes = LumenBoxJson.default.encodeToString(
                PlannedPatchRoutineRequest.serializer(),
                req,
            ).toByteArray(StandardCharsets.UTF_8)

            val res = transport.send(
                TransportRequest(
                    method = "PATCH",
                    path = "/api/v1/routines/${urlEncodePath(routineId)}",
                    headers = mapOf(
                        "Content-Type" to "application/json",
                        "Accept" to "application/json",
                    ),
                    body = bodyBytes,
                    idempotencyKey = UUID.randomUUID().toString(),
                )
            )
            throwIfError(res.statusCode, res.body)

            val updatedServerItem = LumenBoxJson.default.decodeFromString(
                PlannedRoutineSummary.serializer(),
                String(res.body, StandardCharsets.UTF_8),
            ).toDomain()

            val committedList = optimisticList.toMutableList().apply { set(idx, updatedServerItem) }
            offline.putJson(
                ROUTINES_TABLE,
                ROUTINES_ROW,
                ListSerializer(RoutineItemSummary.serializer()),
                committedList,
            )
            committedList
        } catch (err: Throwable) {
            // Roll back optimistic mutation on any transport or HTTP error!
            offline.putJson(
                ROUTINES_TABLE,
                ROUTINES_ROW,
                ListSerializer(RoutineItemSummary.serializer()),
                snapshotBefore,
            )
            throw err
        }
    }

    // ---- Internal Helpers ----

    private fun upsertConversationInCache(
        offline: com.lumenopen.lumenbox.storage.ConnectionOfflineStore,
        summary: ConversationSummary,
    ) {
        val current = offline.getJson(
            CONVERSATIONS_TABLE,
            CONVERSATIONS_ROW,
            ListSerializer(ConversationSummary.serializer()),
        ).orEmpty().associateByTo(LinkedHashMap()) { it.id }
        current[summary.id] = summary
        val sorted = current.values.sortedByDescending { it.updatedAt }
        offline.putJson(
            CONVERSATIONS_TABLE,
            CONVERSATIONS_ROW,
            ListSerializer(ConversationSummary.serializer()),
            sorted,
        )
    }

    private fun removeConversationFromCache(
        offline: com.lumenopen.lumenbox.storage.ConnectionOfflineStore,
        conversationId: String,
    ) {
        val current = offline.getJson(
            CONVERSATIONS_TABLE,
            CONVERSATIONS_ROW,
            ListSerializer(ConversationSummary.serializer()),
        ).orEmpty()
        val remaining = current.filterNot { it.id == conversationId }
        if (remaining.size == current.size) return
        offline.putJson(
            CONVERSATIONS_TABLE,
            CONVERSATIONS_ROW,
            ListSerializer(ConversationSummary.serializer()),
            remaining,
        )
    }

    private fun openStoreOrNull() =
        runCatching { store.openOfflineStore(connectionId) }.getOrNull()

    private fun throwIfError(statusCode: Int, body: ByteArray) {
        if (statusCode in 200..299) return
        val env = runCatching {
            LumenBoxJson.default.decodeFromString(
                ApiErrorEnvelope.serializer(),
                String(body, StandardCharsets.UTF_8),
            )
        }.getOrNull()
        if (env != null) throw ApiEnvelopeException(statusCode, env)
        throw IllegalStateException("API call failed with HTTP $statusCode")
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun urlEncodePath(segment: String): String =
        URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun PlannedStarterTemplate.toDomain(): StarterTemplateSummary = StarterTemplateSummary(
        id = id,
        title = title,
        summary = summary,
        promptTemplate = promptTemplate,
        recommendedAgentId = recommendedAgentId,
        category = category,
    )

    private fun PlannedSlashSkillSummary.toDomain(): SlashSkillSummary = SlashSkillSummary(
        name = name,
        summary = description ?: summary,
        argumentHint = argumentHint,
        slug = slug,
        useText = useText,
    )

    private fun PlannedRoutineSummary.toDomain(): RoutineItemSummary = RoutineItemSummary(
        id = id,
        name = name,
        agentId = agentId,
        agentName = agentName,
        schedule = schedule,
        enabled = enabled,
        hold = hold,
        nextRunAt = nextRunAt,
        lastRunAt = lastRunAt,
        lastStatus = lastStatus,
        spendGuardPaused = spendGuardPaused ?: false,
        spendGuardReason = spendGuardReason,
    )
}
