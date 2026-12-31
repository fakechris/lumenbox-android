package com.lumenopen.lumenbox.auth

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.KeyStoreVault
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.CrossProcessFileLock
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Serializable
private data class RefreshRequestPayload(
    val refreshToken: String,
)

@Serializable
private data class PendingRefreshAttempt(
    val refreshTokenSha256Hex: String,
    val idempotencyKey: String,
)

private data class InMemoryAccessToken(
    val value: String,
    val expiresAtEpochMillis: Long,
    val issuedForRefreshTokenSha256Hex: String,
    /** The device session ([InstallationConnection.connId]) it was issued to. Another sign-in's is never sent. */
    val sessionId: String?,
)

typealias RefreshRoundTrip = suspend (String, TransportRequest) -> TransportResponse

/**
 * Hardware-backed rotating token lifecycle manager (`docs/106 §4.3`, `docs/110 §4.2, §4.5`, INV-2255).
 *
 * Security invariants:
 * 1. **Access tokens live 15 minutes in memory only** — never persisted to disk or vault, and no
 *    `agentbox_who` cookie is ever accepted or sent.
 * 2. **Cross-process & in-process serialization**: concurrent refreshes across coroutines or between the
 *    foreground app and the background Wake-Only notification service serialize through an in-process
 *    [Mutex] plus [CrossProcessFileLock].
 * 3. **Idempotent retry protection**: before calling `POST /api/v1/auth/refresh`, a stable
 *    `Idempotency-Key` bound to the current refresh token's SHA-256 is persisted in [KeyStoreVault];
 *    if a network drop loses the response, the retry sends the exact same `Idempotency-Key` so the
 *    server replays the rotated token pair inside its 30s grace window instead of revoking the family.
 * 4. **Immediate remote wipe**: any `401` with `code == "access-removed"` wipes that organisation's
 *    vault namespace, in-memory token, and encrypted offline cache directory immediately.
 * 5. **One sign-in's credentials at a time**: another manager of this phone may have signed the same
 *    connection in again, so a held access token counts only for the device session it was issued to.
 */
class OrganisationTokenManager(
    private val store: InstallationStore,
    private val vault: KeyStoreVault,
    private val lockDirectory: File,
    private val refreshRoundTrip: RefreshRoundTrip,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val proactiveRefreshSkewMillis: Long = 30_000L,
    private val sessionKind: InstallationConnection.Kind = InstallationConnection.Kind.ORGANISATION,
) {
    companion object {
        const val DEFAULT_ACCESS_TOKEN_TTL_SECONDS = 900L // 15 minutes
        private const val PENDING_REFRESH_KEY = "pendingRefreshAttempt"
    }

    private val memoryTokens = ConcurrentHashMap<String, InMemoryAccessToken>()
    private val mutexes = ConcurrentHashMap<String, Mutex>()

    init {
        lockDirectory.mkdirs()
    }

    fun seedAuthenticatedSession(
        connectionId: String,
        accessToken: String,
        expiresInSeconds: Long = DEFAULT_ACCESS_TOKEN_TTL_SECONDS,
        refreshToken: String,
    ) {
        store.saveRefreshToken(connectionId, refreshToken)
        vault.write("conn.$connectionId", PENDING_REFRESH_KEY, ByteArray(0))
        val rtHash = sha256Hex(refreshToken)
        memoryTokens[connectionId] = InMemoryAccessToken(
            value = accessToken,
            expiresAtEpochMillis = clockMillis() + expiresInSeconds.coerceAtLeast(1L) * 1_000L,
            issuedForRefreshTokenSha256Hex = rtHash,
            sessionId = currentSession(connectionId),
        )
    }

    fun peekAccessTokenInMemory(connectionId: String): String? =
        heldToken(connectionId, currentSession(connectionId))?.value

    private fun currentSession(connectionId: String): String? = store.findById(connectionId)?.connId

    /** The unexpired access token held for this device session. */
    private fun heldToken(connectionId: String, sessionId: String?): InMemoryAccessToken? =
        memoryTokens[connectionId]?.takeIf {
            it.sessionId == sessionId && clockMillis() + proactiveRefreshSkewMillis < it.expiresAtEpochMillis
        }

    fun clearMemoryToken(connectionId: String) {
        memoryTokens.remove(connectionId)
    }

    /**
     * Returns a valid in-memory access token, rotating the stored refresh token under
     * [CrossProcessFileLock] if expired, missing, or [forceRefresh] is true. When the connection is
     * signed in again meanwhile, the answer is the new session's token.
     */
    suspend fun validAccessToken(connectionId: String, forceRefresh: Boolean = false): String {
        var force = forceRefresh
        while (true) {
            val sessionId = currentSession(connectionId)
            try {
                return validAccessToken(connectionId, force, sessionId)
            } catch (err: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (currentSession(connectionId) == sessionId) throw err
                force = false
            }
        }
    }

    internal suspend fun validAccessToken(
        connectionId: String,
        forceRefresh: Boolean,
        sessionId: String?,
        refresh: RefreshRoundTrip = refreshRoundTrip,
    ): String {
        val session = sessionId ?: currentSession(connectionId)
        if (!forceRefresh) {
            heldToken(connectionId, session)?.let { return it.value }
        }
        val previousToken = memoryTokens[connectionId]?.value
        val mutex = mutexes.computeIfAbsent(connectionId) { Mutex() }
        return mutex.withLock {
            if (!forceRefresh) {
                heldToken(connectionId, session)?.let { return@withLock it.value }
            } else {
                // Another coroutine may have already rotated while we waited on the mutex!
                val current = heldToken(connectionId, session)
                if (current != null && current.value != previousToken) return@withLock current.value
            }

            withContext(Dispatchers.IO) {
                val lockFile = File(lockDirectory, "refresh-$connectionId.lock")
                CrossProcessFileLock.withLock(lockFile) {
                    rotateUnderCrossProcessLock(connectionId, previousToken, forceRefresh, sessionId, refresh)
                }
            }
        }
    }

    /**
     * Creates an [ApiTransport] for [connectionId] that automatically attaches the 15-minute
     * in-memory `Bearer` token, refreshes once on an expired token `401`, and wipes immediately
     * on `401 code: "access-removed"`. When bound to a device session, an in-flight response
     * cannot touch credentials or return data after that session is replaced.
     */
    fun createAuthenticatedTransport(
        connectionId: String,
        sessionId: String? = null,
        roundTrip: suspend (baseOrigin: String, request: TransportRequest, headers: Map<String, String>) -> TransportResponse,
    ): ApiTransport = createBoundTransport(connectionId, sessionId, refreshRoundTrip, roundTrip)

    internal fun createBoundTransport(
        connectionId: String,
        sessionId: String?,
        refresh: RefreshRoundTrip,
        roundTrip: suspend (String, TransportRequest, Map<String, String>) -> TransportResponse,
    ): ApiTransport = ApiTransport { request ->
        val conn = forSession(connectionId, sessionId) {
            store.findById(connectionId) ?: throw OrganisationAuthException(AuthProblem.CONNECTION_MISSING)
        }
        val token = validAccessToken(connectionId, forceRefresh = false, sessionId = sessionId, refresh = refresh)
        val firstResponse = executeOnce(conn.serverOriginOrRelayUrl, connectionId, sessionId, request, token, roundTrip)
        if (firstResponse.statusCode != 401) {
            return@ApiTransport firstResponse
        }
        // Note: if 401 was `access-removed`, `executeOnce` already wiped and threw ApiEnvelopeException!
        val refreshedToken = validAccessToken(connectionId, forceRefresh = true, sessionId = sessionId, refresh = refresh)
        executeOnce(conn.serverOriginOrRelayUrl, connectionId, sessionId, request, refreshedToken, roundTrip)
    }

    private fun rotateUnderCrossProcessLock(
        connectionId: String,
        previousAccessToken: String?,
        forceRefresh: Boolean,
        sessionId: String?,
        refresh: RefreshRoundTrip,
    ): String {
        val connection = store.findById(connectionId)
            ?: throw OrganisationAuthException(AuthProblem.CONNECTION_MISSING)
        val storedRefreshToken = forSession(connectionId, sessionId) {
            store.readRefreshToken(connectionId) ?: throw OrganisationAuthException(AuthProblem.MISSING_REFRESH_TOKEN)
        }
        val storedRtHash = sha256Hex(storedRefreshToken)
        // Below this point `presentedToken` is the token the request carries, which a `409` may change.

        val currentMem = heldToken(connectionId, sessionId ?: connection.connId)
        if (currentMem != null) {
            // On a forced refresh the bearer held is reused only if it is another one than was refused,
            // and was issued for the refresh token this device holds now: after another coordinator of
            // this phone rotated the pair, the stored token is the one to spend, not the refused bearer.
            val reusable = !forceRefresh ||
                (currentMem.value != previousAccessToken && currentMem.issuedForRefreshTokenSha256Hex == storedRtHash)
            if (reusable) {
                return currentMem.value
            }
        }

        // One presentation of the stored refresh token; a `409 refresh-superseded` may ask for another.
        var presentedToken = storedRefreshToken
        var presentations = 0
        while (true) {
            presentations++
            val presentedRtHash = sha256Hex(presentedToken)
            // Reuse the persisted Idempotency-Key if an earlier attempt for this exact refreshToken crashed/dropped!
            val idempotencyKey = forSession(connectionId, sessionId) {
                val existingAttempt = readPendingAttempt(connectionId)
                if (existingAttempt != null && existingAttempt.refreshTokenSha256Hex == presentedRtHash) {
                    existingAttempt.idempotencyKey
                } else {
                    UUID.randomUUID().toString().also { freshKey ->
                        writePendingAttempt(connectionId, PendingRefreshAttempt(presentedRtHash, freshKey))
                    }
                }
            }

            val reqBody = LumenBoxJson.default.encodeToString(
                RefreshRequestPayload.serializer(),
                RefreshRequestPayload(refreshToken = presentedToken),
            ).toByteArray(StandardCharsets.UTF_8)

            val response = kotlinx.coroutines.runBlocking {
                refresh(
                    connection.serverOriginOrRelayUrl,
                    TransportRequest(
                        method = "POST",
                        path = "/api/v1/auth/refresh",
                        headers = mapOf(
                            "Content-Type" to "application/json",
                            "Accept" to "application/json",
                            "Idempotency-Key" to idempotencyKey,
                        ),
                        body = reqBody,
                        idempotencyKey = idempotencyKey,
                    ),
                )
            }
            forSession(connectionId, sessionId) {}

            if (response.statusCode == 409) {
                val env = decodeErrorEnvelopeOrNull(response.body)
                if (env != null && env.code == "refresh-superseded") {
                    // Spent under some other key, by a process that then could not keep the pair; nothing
                    // ended. The newer token is where this device keeps its tokens when it was kept at
                    // all; when it was not, the device signs in again (`docs/110 §4.4`).
                    val newest = forSession(connectionId, sessionId) { store.readRefreshToken(connectionId) }
                    if (newest != null && newest != presentedToken) {
                        // A newer token is kept; present it, or leave it for the next refresh to.
                        if (presentations < 3) {
                            presentedToken = newest
                            continue
                        }
                        throw ApiEnvelopeException(409, env)
                    }
                    forSession(connectionId, sessionId) { clearCredentials(connectionId) }
                    throw ApiEnvelopeException(409, env)
                }
                // Any other 409 is a refusal like the rest.
            }
            if (response.statusCode == 401) {
                val env = decodeErrorEnvelopeOrNull(response.body)
                if (env != null && env.isAccessRemoved) {
                    forSession(connectionId, sessionId) { wipeOnAccessRemoved(connectionId) }
                    throw ApiEnvelopeException(401, env)
                }
                if (env != null) {
                    throw ApiEnvelopeException(401, env)
                }
                throw OrganisationAuthException(AuthProblem.REFRESH_DENIED_HTTP, httpStatus = 401)
            }
            if (response.statusCode !in 200..299) {
                val env = decodeErrorEnvelopeOrNull(response.body)
                if (env != null) throw ApiEnvelopeException(response.statusCode, env)
                throw OrganisationAuthException(AuthProblem.REFRESH_FAILED_HTTP, httpStatus = response.statusCode)
            }

            val obj = LumenBoxJson.default.parseToJsonElement(String(response.body, StandardCharsets.UTF_8)).jsonObject
            val nextAccessToken = obj["accessToken"]?.jsonPrimitive?.contentOrNull
                ?: throw OrganisationAuthException(AuthProblem.REFRESH_RESPONSE_MISSING_ACCESS_TOKEN)
            val nextRefreshToken = obj["refreshToken"]?.jsonPrimitive?.contentOrNull
                ?: throw OrganisationAuthException(AuthProblem.REFRESH_RESPONSE_MISSING_REFRESH_TOKEN)
            val expiresIn = obj["expiresInSeconds"]?.jsonPrimitive?.longOrNull
                ?: obj["expiresIn"]?.jsonPrimitive?.longOrNull
                ?: DEFAULT_ACCESS_TOKEN_TTL_SECONDS

            forSession(connectionId, sessionId) {
                store.saveRefreshToken(connectionId, nextRefreshToken)
                clearPendingAttempt(connectionId)
                memoryTokens[connectionId] = InMemoryAccessToken(
                    value = nextAccessToken,
                    expiresAtEpochMillis = clockMillis() + expiresIn.coerceAtLeast(1L) * 1_000L,
                    issuedForRefreshTokenSha256Hex = sha256Hex(nextRefreshToken),
                    sessionId = sessionId ?: connection.connId,
                )
            }
            return nextAccessToken
        }
    }

    /** What is left of a device's sign-in when its refresh token can no longer be presented: nothing. */
    private fun clearCredentials(connectionId: String) {
        memoryTokens.remove(connectionId)
        vault.write("conn.$connectionId", "refreshToken", ByteArray(0))
        clearPendingAttempt(connectionId)
    }

    private suspend fun executeOnce(
        baseOrigin: String,
        connectionId: String,
        sessionId: String?,
        request: TransportRequest,
        accessToken: String,
        roundTrip: suspend (String, TransportRequest, Map<String, String>) -> TransportResponse,
    ): TransportResponse {
        val mergedHeaders = LinkedHashMap<String, String>()
        request.authenticatedHeaders()
            .filterKeys { !it.equals("cookie", ignoreCase = true) }
            .forEach { (k, v) -> mergedHeaders[k] = v }
        request.idempotencyKey?.let { mergedHeaders["Idempotency-Key"] = it }
        mergedHeaders["Authorization"] = "Bearer $accessToken"

        forSession(connectionId, sessionId) {}
        val res = roundTrip(baseOrigin, request, mergedHeaders)
        return forSession(connectionId, sessionId) {
            if (res.statusCode == 401 && res.body.isNotEmpty()) {
                val env = decodeErrorEnvelopeOrNull(res.body)
                if (env != null && env.isAccessRemoved) {
                    wipeOnAccessRemoved(connectionId)
                    throw ApiEnvelopeException(401, env)
                }
            }
            res
        }
    }

    private fun <T> forSession(connectionId: String, sessionId: String?, action: () -> T): T =
        if (sessionId == null) action() else store.withCurrentDeviceSession(connectionId, sessionId, sessionKind, action)

    private fun wipeOnAccessRemoved(connectionId: String) {
        memoryTokens.remove(connectionId)
        store.wipeConnection(connectionId)
        File(lockDirectory, "refresh-$connectionId.lock").delete()
    }

    private fun decodeErrorEnvelopeOrNull(body: ByteArray): ApiErrorEnvelope? =
        runCatching {
            LumenBoxJson.default.decodeFromString(
                ApiErrorEnvelope.serializer(),
                String(body, StandardCharsets.UTF_8),
            )
        }.getOrNull()

    private fun readPendingAttempt(connectionId: String): PendingRefreshAttempt? {
        val raw = vault.read("conn.$connectionId", PENDING_REFRESH_KEY) ?: return null
        if (raw.isEmpty()) return null
        return runCatching {
            LumenBoxJson.default.decodeFromString(
                PendingRefreshAttempt.serializer(),
                String(raw, StandardCharsets.UTF_8),
            )
        }.getOrNull()
    }

    private fun writePendingAttempt(connectionId: String, attempt: PendingRefreshAttempt) {
        val bytes = LumenBoxJson.default.encodeToString(PendingRefreshAttempt.serializer(), attempt)
            .toByteArray(StandardCharsets.UTF_8)
        vault.write("conn.$connectionId", PENDING_REFRESH_KEY, bytes)
    }

    private fun clearPendingAttempt(connectionId: String) {
        vault.write("conn.$connectionId", PENDING_REFRESH_KEY, ByteArray(0))
    }

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
