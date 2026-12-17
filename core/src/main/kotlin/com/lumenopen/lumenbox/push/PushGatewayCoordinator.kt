package com.lumenopen.lumenbox.push

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.DevicePush
import com.lumenopen.lumenbox.generated.models.DevicePushRequest
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Push delivery channel identifier (`docs/110 §5.3–§5.4`, INV-2259):
 * supports Google FCM alongside domestic Android system push channels carrying identical
 * zero-content `{ connId, seq }` wake envelopes.
 */
@Serializable
enum class PushChannelKind(val wireName: String) {
    @SerialName("fcm") FCM("fcm"),
    @SerialName("huawei_hms") HUAWEI_HMS("huawei_hms"),
    @SerialName("xiaomi_mipush") XIAOMI_MIPUSH("xiaomi_mipush"),
    @SerialName("oppo_heytap") OPPO_HEYTAP("oppo_heytap"),
    @SerialName("vivo_push") VIVO_PUSH("vivo_push"),
    @SerialName("honor_push") HONOR_PUSH("honor_push");

    companion object {
        fun fromWire(raw: String): PushChannelKind =
            entries.firstOrNull { it.wireName.equals(raw.trim(), ignoreCase = true) } ?: FCM
    }
}

data class NativePushRegistrationToken(
    val channel: PushChannelKind,
    val nativeToken: String,
)

/**
 * Pluggable provider for FCM or domestic OEM vendor system push SDKs (`docs/110 §5.4`).
 * In GMS environments, FCM provides the token; in non-GMS domestic enterprise deployments,
 * vendor push adapters implement this interface while DingTalk/Feishu `lumenbox://open/...`
 * card deep-links provide dual-insurance reachability.
 */
fun interface NativePushChannelAdapter {
    val channel: PushChannelKind get() = PushChannelKind.FCM
    suspend fun obtainNativeToken(): NativePushRegistrationToken?
}

@Serializable
data class QuietHoursPreference(
    val startLocalTime: String,
    val endLocalTime: String,
    val timezone: String,
)

@Serializable
enum class PushNotificationLevel(val wireName: String) {
    @SerialName("needs-you-only") NEEDS_YOU_ONLY("needs-you-only"),
    @SerialName("needs-you-and-completions") NEEDS_YOU_AND_COMPLETIONS("needs-you-and-completions"),
    @SerialName("off") OFF("off"),
}

@Serializable
data class ConnectionPushPreferences(
    val level: PushNotificationLevel = PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS,
    val quietHours: QuietHoursPreference? = null,
)

@Serializable
data class PushGatewayRegisterRequest(
    val appId: String,
    val deviceId: String,
    val platform: String = "android",
    val channel: String,
    val nativePushToken: String,
)

@Serializable
data class PushGatewayRegisterResponse(
    val pushToken: String,
    val channel: String? = null,
)

@Serializable
private data class FcmGatewayRegisterRequest(
    val appId: String,
    val deviceId: String,
    val pushToken: String,
    val platform: String = "android",
    val provider: String = "fcm",
)

@Serializable
private data class FcmGatewayRegisterResponse(val token: String)

@Serializable
data class PushGatewayUnregisterRequest(
    val appId: String,
    val deviceId: String,
)

/**
 * Stateless Wake-Only push gateway client (`push.lumenbox.com`, `docs/110 §5.3`, INV-2215 / INV-2259).
 *
 * Exchanges `(appId, deviceId, platform="android", channel, nativePushToken)` for an unguessable
 * ~131-bit capability wrapper `LumenPushToken[<22-char-base62>]` and caches it in the hardware-backed
 * vault. Honours `AGENTBOX_PUSH_GATEWAY_URL` for white-label / self-hosted enterprise gateways.
 */
class PushGatewayClient(
    private val store: InstallationStore,
    private val appId: String = DEFAULT_APP_ID,
    private val gatewayOriginOverride: String? = null,
    private val envLookup: (String) -> String? = { System.getenv(it) },
    private val unauthenticatedRoundTrip: suspend (baseOrigin: String, request: TransportRequest) -> TransportResponse =
        { origin, req ->
            val headers = LinkedHashMap(req.headers)
            req.idempotencyKey?.let { headers["Idempotency-Key"] = it }
            OrganisationSessionCoordinator.defaultHttpsRoundTrip(origin, req, headers)
        },
) {
    private val registrationLock = Mutex()
    private var fcmRegistration: Pair<String, String>? = null

    companion object {
        const val DEFAULT_PUSH_GATEWAY_URL = "https://push.lumenbox.com"
        const val ENV_PUSH_GATEWAY_URL = "AGENTBOX_PUSH_GATEWAY_URL"
        const val DEFAULT_APP_ID = "com.lumenopen.lumenbox"
    }

    fun resolveGatewayOrigin(): String {
        val candidate = gatewayOriginOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: envLookup(ENV_PUSH_GATEWAY_URL)?.trim()?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_PUSH_GATEWAY_URL
        val normalized = candidate.trimEnd('/')
        val lower = normalized.lowercase()
        require(
            lower.startsWith("https://") ||
                lower.startsWith("http://127.0.0.1") ||
                lower.startsWith("http://localhost") ||
                lower.startsWith("http://[::1]")
        ) {
            "Push gateway URL must use HTTPS (or loopback for hermetic tests): $normalized"
        }
        return normalized
    }

    fun readCachedCapabilityToken(): String? =
        store.readCachedPushCapabilityToken()?.takeIf { LumenPushToken.isValid(it) }

    suspend fun registerNativePushToken(registration: NativePushRegistrationToken): String = registrationLock.withLock {
        val nativeToken = registration.nativeToken.trim()
        require(nativeToken.isNotEmpty()) { "nativePushToken must not be blank" }
        val isFcm = registration.channel == PushChannelKind.FCM
        if (isFcm) fcmRegistration?.takeIf { it.first == nativeToken }?.let { return@withLock it.second }
        val deviceId = store.getOrCreatePushInstallationDeviceId()
        val body = if (isFcm) {
            // The stock gateway's strict schema uses pushToken on input and token on output.
            LumenBoxJson.default.encodeToString(
                FcmGatewayRegisterRequest.serializer(),
                FcmGatewayRegisterRequest(appId, deviceId, nativeToken),
            )
        } else {
            LumenBoxJson.default.encodeToString(
                PushGatewayRegisterRequest.serializer(),
                PushGatewayRegisterRequest(appId, deviceId, channel = registration.channel.wireName, nativePushToken = nativeToken),
            )
        }

        val res = unauthenticatedRoundTrip(
            resolveGatewayOrigin(),
            TransportRequest(
                method = "POST",
                path = "/v1/devices/register",
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "Accept" to "application/json",
                ),
                body = body.toByteArray(StandardCharsets.UTF_8),
                idempotencyKey = UUID.randomUUID().toString(),
            ),
        )
        if (res.statusCode !in 200..299) {
            throw IllegalStateException("Push gateway registration failed with HTTP ${res.statusCode}")
        }
        val responseBody = String(res.body, StandardCharsets.UTF_8)
        val token = if (isFcm) {
            LumenBoxJson.default.decodeFromString(FcmGatewayRegisterResponse.serializer(), responseBody).token
        } else {
            LumenBoxJson.default.decodeFromString(PushGatewayRegisterResponse.serializer(), responseBody).pushToken
        }
        require(LumenPushToken.isValid(token)) {
            "Gateway returned malformed LumenPushToken capability wrapper"
        }
        store.saveCachedPushCapabilityToken(token, registration.channel.wireName)
        fcmRegistration = if (isFcm) nativeToken to token else null
        token
    }

    suspend fun unregisterDeviceFromGateway(): Boolean = registrationLock.withLock {
        val deviceId = store.getOrCreatePushInstallationDeviceId()
        val bodyBytes = LumenBoxJson.default.encodeToString(
            PushGatewayUnregisterRequest.serializer(),
            PushGatewayUnregisterRequest(appId = appId, deviceId = deviceId),
        ).toByteArray(StandardCharsets.UTF_8)

        val res = unauthenticatedRoundTrip(
            resolveGatewayOrigin(),
            TransportRequest(
                method = "POST",
                path = "/v1/devices/unregister",
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "Accept" to "application/json",
                ),
                body = bodyBytes,
                idempotencyKey = UUID.randomUUID().toString(),
            ),
        )
        store.clearCachedPushCapabilityToken()
        val success = res.statusCode in 200..299
        if (success) fcmRegistration = null
        success
    }
}

/**
 * Synchronizes the device's `LumenPushToken[...]` capability wrapper, random per-installation `connId`,
 * and per-connection notification preferences (`needs-you-only` / `needs-you-and-completions` / `off` +
 * optional `quietHours`) to each personal Mac (`Noise_IK`) or organisation server (`HTTPS`) via
 * `PUT /api/v1/devices/self/push` and `DELETE /api/v1/devices/self/push` (`docs/106 §4.2`, `docs/110 §5.3`).
 */
/** What became of telling the installations after a change made to all of them (`INV-2763`). */
data class PushSwitchOutcome(val told: List<String>, val notTold: List<String>)

class DevicePushSyncCoordinator(
    private val store: InstallationStore,
    private val gatewayClient: PushGatewayClient,
    private val channelAdapters: List<NativePushChannelAdapter> = emptyList(),
    private val transportForConnection: (String) -> ApiTransport?,
) {
    companion object {
        private const val PREFS_TABLE = "pushPreferences"
        private const val PREFS_ROW = "self"
        private const val TOLD_ROW = "told"
        private const val REMEMBERED_ROW = "remembered"
        private const val MAX_RECONCILE_PASSES = 4

        // Shared per InstallationStore so coordinators in MainActivity and LumenBoxMessagingService
        // serialize syncs for the same installation across instances without leaking test stores.
        private val storeSyncMutexes = WeakHashMap<InstallationStore, ConcurrentHashMap<String, Mutex>>()

        private fun syncMutexFor(store: InstallationStore, connectionId: String): Mutex {
            val byConnection = synchronized(storeSyncMutexes) {
                storeSyncMutexes.getOrPut(store) { ConcurrentHashMap() }
            }
            return byConnection.computeIfAbsent(connectionId) { Mutex() }
        }
    }

    private fun syncMutexFor(connectionId: String): Mutex = syncMutexFor(store, connectionId)

    fun readPreferences(connectionId: String): ConnectionPushPreferences =
        runCatching {
            store.openOfflineStore(connectionId).getJson(
                PREFS_TABLE,
                PREFS_ROW,
                ConnectionPushPreferences.serializer(),
            )
        }.getOrNull() ?: ConnectionPushPreferences()

    /** A change made here is not told to the installation until it is synced: the mark goes, with the change. */
    fun savePreferencesLocal(connectionId: String, preferences: ConnectionPushPreferences) {
        val offline = store.openOfflineStore(connectionId)
        offline.putJson(
            PREFS_TABLE,
            PREFS_ROW,
            ConnectionPushPreferences.serializer(),
            preferences,
        )
        offline.deleteRow(PREFS_TABLE, TOLD_ROW)
    }

    /**
     * Whether the installation was told of the preferences this phone holds now (`INV-2763`).
     * The marker carries what was sent, and is checked against what is held; syncs per installation
     * are serialized so an older request cannot overtake a newer one and leave a stale marker.
     */
    fun installationTold(connectionId: String): Boolean {
        val told = runCatching { store.openOfflineStore(connectionId).getText(PREFS_TABLE, TOLD_ROW) }.getOrNull() ?: return false
        return told == fingerprintOf(readPreferences(connectionId))
    }

    private fun clearTold(connectionId: String) {
        store.openOfflineStore(connectionId).deleteRow(PREFS_TABLE, TOLD_ROW)
    }

    private fun markTold(connectionId: String, preferences: ConnectionPushPreferences): Boolean {
        val fingerprint = fingerprintOf(preferences)
        if (fingerprintOf(readPreferences(connectionId)) != fingerprint) {
            clearTold(connectionId)
            return false
        }
        store.openOfflineStore(connectionId).putText(PREFS_TABLE, TOLD_ROW, fingerprint)
        return true
    }

    /** The preferences as they went over the wire, to know an acknowledgement by. */
    private fun fingerprintOf(preferences: ConnectionPushPreferences): String =
        LumenBoxJson.default.encodeToString(ConnectionPushPreferences.serializer(), preferences)

    /**
     * Turns notifications from every installation off at once (`INV-2763`). The contract has no
     * switch of its own, so this is what it is: every installation's level is set to off on this
     * phone first — all of them, before any installation is told — and what each had is kept, to
     * be given back by [restoreAll]. An installation this phone cannot reach now keeps its new
     * level here and is told the next time it is synced.
     */
    suspend fun turnAllOff(onLocalSaved: () -> Unit = {}): PushSwitchOutcome {
        val connections = store.listConnections()
        for (connection in connections) {
            val current = readPreferences(connection.id)
            if (current.level != PushNotificationLevel.OFF) {
                store.openOfflineStore(connection.id).putJson(
                    PREFS_TABLE,
                    REMEMBERED_ROW,
                    ConnectionPushPreferences.serializer(),
                    current,
                )
            }
            savePreferencesLocal(connection.id, ConnectionPushPreferences(level = PushNotificationLevel.OFF, quietHours = current.quietHours))
        }
        onLocalSaved()
        return tellEach(connections)
    }

    /**
     * Turns them on again: what each installation had before [turnAllOff] is given back — one
     * that was already off before the switch stays off — and stored first, then told.
     */
    suspend fun restoreAll(onLocalSaved: () -> Unit = {}): PushSwitchOutcome {
        val connections = store.listConnections()
        for (connection in connections) {
            val offline = store.openOfflineStore(connection.id)
            val remembered = runCatching {
                offline.getJson(PREFS_TABLE, REMEMBERED_ROW, ConnectionPushPreferences.serializer())
            }.getOrNull() ?: continue
            // Save the restored preference before deleting what was remembered of it:
            // interrupted in between, the next try still finds the remembered preference.
            val current = readPreferences(connection.id)
            savePreferencesLocal(connection.id, current.copy(level = remembered.level))
            offline.deleteRow(PREFS_TABLE, REMEMBERED_ROW)
        }
        onLocalSaved()
        return tellEach(connections)
    }

    private suspend fun tellEach(connections: List<com.lumenopen.lumenbox.storage.InstallationConnection>): PushSwitchOutcome {
        val told = mutableListOf<String>()
        val notTold = mutableListOf<String>()
        for (connection in connections) {
            val ok = runCatching { syncConnectionPush(connection.id) }.getOrDefault(false)
            if (ok) told += connection.id else notTold += connection.id
        }
        return PushSwitchOutcome(told = told, notTold = notTold)
    }

    /**
     * Resolves a native token from the first available channel (FCM first, then configured domestic
     * vendor push channels), exchanges it for `LumenPushToken[...]` at the gateway, and returns it.
     */
    suspend fun ensureCapabilityToken(): Pair<String, PushChannelKind>? {
        for (adapter in channelAdapters) {
            val nativeReg = runCatching { adapter.obtainNativeToken() }.getOrNull()
            if (nativeReg != null && nativeReg.nativeToken.isNotBlank()) {
                val capability = gatewayClient.registerNativePushToken(nativeReg)
                return capability to nativeReg.channel
            }
        }
        val cached = gatewayClient.readCachedCapabilityToken() ?: return null
        val ch = store.readCachedPushChannel()?.let { PushChannelKind.fromWire(it) } ?: PushChannelKind.FCM
        return cached to ch
    }

    /**
     * Syncs `PUT /api/v1/devices/self/push` (or `DELETE` when off) for one installation connection.
     *
     * Serializes per installation — including transport-level retries — reads current local
     * preferences inside that lock, and reconciles intervening changes before marking them told.
     */
    suspend fun syncConnectionPush(
        connectionId: String,
        preferencesOverride: ConnectionPushPreferences? = null,
    ): Boolean {
        val connection = store.findById(connectionId) ?: return false
        val kind = connection.kind
        val connId = connection.connId
        preferencesOverride?.let { prefs ->
            store.withCurrentDeviceSession(connectionId, connId, kind) { savePreferencesLocal(connectionId, prefs) }
        }

        return syncMutexFor(connectionId).withLock {
            repeat(MAX_RECONCILE_PASSES) {
                val prefs = store.withCurrentDeviceSession(connectionId, connId, kind) { readPreferences(connectionId) }
                val ok = if (prefs.level == PushNotificationLevel.OFF) {
                    sendDeleteLocked(connection)
                } else {
                    sendPutLocked(connection, prefs)
                }
                if (!ok) return@withLock false
                if (store.withCurrentDeviceSession(connectionId, connId, kind) { markTold(connectionId, prefs) }) {
                    return@withLock true
                }
            }
            false
        }
    }

    private suspend fun sendPutLocked(
        connection: InstallationConnection,
        prefs: ConnectionPushPreferences,
    ): Boolean {
        val transport = transportForConnection(connection.id) ?: return false
        val (capabilityToken, _) = ensureCapabilityToken() ?: return false
        if (store.findById(connection.id)?.connId != connection.connId) return false
        require(LumenPushToken.isValid(capabilityToken)) { "Invalid LumenPushToken" }

        // `DevicePushRequest { pushToken, connId, level?, quietFrom?, quietUntil?, timeZone? }` (docs/110 §5.1):
        // the server's `level` is `needs-you` or `needs-you-and-completions`; off is `DELETE`, made above.
        val wireLevel = when (prefs.level) {
            PushNotificationLevel.NEEDS_YOU_ONLY -> "needs-you"
            PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS -> "needs-you-and-completions"
            PushNotificationLevel.OFF -> "needs-you"
        }
        val reqBody = LumenBoxJson.default.encodeToString(
            DevicePushRequest.serializer(),
            DevicePushRequest(
                pushToken = capabilityToken,
                connId = connection.connId,
                level = wireLevel,
                quietFrom = prefs.quietHours?.startLocalTime,
                quietUntil = prefs.quietHours?.endLocalTime,
                timeZone = prefs.quietHours?.timezone,
            ),
        ).toByteArray(StandardCharsets.UTF_8)

        val res = transport.send(
            TransportRequest(
                method = "PUT",
                path = "/api/v1/devices/self/push",
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "Accept" to "application/json",
                ),
                body = reqBody,
                idempotencyKey = UUID.randomUUID().toString(),
            )
        )
        throwIfError(res.statusCode, res.body)
        val push = LumenBoxJson.default.decodeFromString(
            DevicePush.serializer(),
            String(res.body, StandardCharsets.UTF_8),
        )
        val expectedDevice = connection.personalMetadata?.deviceId
        return push.deviceId.isNotBlank() && push.connId == connection.connId &&
            (expectedDevice == null || push.deviceId == expectedDevice)
    }

    /** Calls `DELETE /api/v1/devices/self/push` on the target installation. */
    suspend fun disableConnectionPush(connectionId: String): Boolean =
        syncMutexFor(connectionId).withLock {
            val connection = store.findById(connectionId) ?: return@withLock false
            val sent = readPreferences(connectionId).copy(level = PushNotificationLevel.OFF)
            if (!sendDeleteLocked(connection)) return@withLock false
            store.withCurrentDeviceSession(connection.id, connection.connId, connection.kind) { markTold(connectionId, sent) }
            true
        }

    private suspend fun sendDeleteLocked(connection: InstallationConnection): Boolean {
        val transport = transportForConnection(connection.id) ?: return false
        if (store.findById(connection.id)?.connId != connection.connId) return false
        val res = transport.send(
            TransportRequest(
                method = "DELETE",
                path = "/api/v1/devices/self/push",
                headers = mapOf("Accept" to "application/json"),
                idempotencyKey = UUID.randomUUID().toString(),
            )
        )
        throwIfError(res.statusCode, res.body)
        return true
    }

    /** Syncs push capability across all configured installations that currently have a live transport. */
    suspend fun syncAllConnections(): Int {
        var synced = 0
        for (conn in store.listConnections()) {
            val ok = try {
                syncConnectionPush(conn.id)
            } catch (_: Throwable) {
                false
            }
            if (ok) synced++
        }
        return synced
    }

    private fun throwIfError(statusCode: Int, body: ByteArray) {
        if (statusCode in 200..299) return
        val env = runCatching {
            LumenBoxJson.default.decodeFromString(
                ApiErrorEnvelope.serializer(),
                String(body, StandardCharsets.UTF_8),
            )
        }.getOrNull()
        if (env != null) throw ApiEnvelopeException(statusCode, env)
        throw IllegalStateException("Push self-config API failed with HTTP $statusCode")
    }
}
