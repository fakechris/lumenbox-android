package com.lumenopen.lumenbox.session

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.conversation.LiveSseConnector
import com.lumenopen.lumenbox.conversation.RelayAccessToken
import com.lumenopen.lumenbox.inbox.InboxCache
import com.lumenopen.lumenbox.relay.ConnectedPhoneSession
import com.lumenopen.lumenbox.relay.DirectCandidateValidator
import com.lumenopen.lumenbox.relay.DirectCandidatesInfo
import com.lumenopen.lumenbox.relay.HostSleepingInfo
import com.lumenopen.lumenbox.relay.NoiseRelayException
import com.lumenopen.lumenbox.relay.ParsedPairingOffer
import com.lumenopen.lumenbox.relay.TransportPathMode
import com.lumenopen.lumenbox.relay.VirtualHttpRequest
import com.lumenopen.lumenbox.relay.WebSocketRelayConnector
import com.lumenopen.lumenbox.relay.X25519Keypair
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.ConnectionOfflineStore
import com.lumenopen.lumenbox.storage.InstallationPresence
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.OfflineCacheCorruptedException
import com.lumenopen.lumenbox.storage.PersonalInstallationAlreadyExistsException
import com.lumenopen.lumenbox.storage.KeyStoreVault
import com.lumenopen.lumenbox.storage.VaultReadException
import com.lumenopen.lumenbox.storage.PersonalMacPairingMetadata
import com.lumenopen.lumenbox.security.StepUpSecurityPolicy
import com.lumenopen.lumenbox.security.StepUpSigner
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.EncryptedRelayTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.EOFException
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64
import java.util.logging.Logger

@Serializable
data class PairedDeviceSummary(
    val id: String,
    val name: String,
    val platform: String,
    val lastSeenAt: String? = null,
    val isCurrentDevice: Boolean = false,
)

@Serializable
private data class PersistedHostStatus(
    val sleeping: Boolean,
    val lastSeenAt: String,
    val reason: String = "suspend",
)

/**
 * Why the personal Mac session ended, or this phone can no longer be signed in to it (`INV-2764`):
 * the kind the app turns into words from resources. `MacSessionException.message` stays a short
 * English log line, never a sentence for the person.
 */
enum class MacSessionProblem {
    /** The encrypted session to the Mac dropped; reconnect. */
    MAC_DISCONNECTED,

    /** The Mac signed this phone in at pairing, but its credential is gone; pair again. */
    PAIRING_CREDENTIAL_LOST,
}

/** The personal Mac session cannot be used; `message` names the problem, for logs and tests. */
class MacSessionException(val problem: MacSessionProblem) : RuntimeException("mac_session: ${problem.name}")

sealed interface PersonalMacSessionState {
    data object Unpaired : PersonalMacSessionState
    data class Pairing(val displayName: String) : PersonalMacSessionState
    data class Connecting(
        val installationId: String,
        val displayName: String,
        val lastSeenAt: String?,
    ) : PersonalMacSessionState

    data class Online(
        val installationId: String,
        val displayName: String,
        val deviceId: String,
        val mode: TransportPathMode,
        val selectedUrl: String,
        val scopes: List<String>,
        val connectedAt: String,
    ) : PersonalMacSessionState

    /**
     * Entered immediately upon receiving an authenticated `host_sleeping` control frame (`docs/110 §3.3`),
     * surfacing the "Mac 已休眠（最后在线时间）" banner without waiting on socket read timeouts.
     */
    data class HostSleeping(
        val installationId: String,
        val displayName: String,
        val lastSeenAt: String,
        val reason: String,
    ) : PersonalMacSessionState

    /**
     * [problem] is the kind the app words (null when nothing more is known than the code);
     * [errorCode] and [detail] keep the raw cause for logs and diagnostics.
     */
    data class Disconnected(
        val installationId: String,
        val displayName: String,
        val errorCode: String?,
        val problem: MacSessionProblem? = null,
        val detail: String? = null,
        val lastSeenAt: String?,
    ) : PersonalMacSessionState
}

/**
 * Coordinates Personal Mac `#fragment` QR pairing (`Noise_NK`), persistent `Noise_IK` sessions,
 * `host_sleeping` banner transitions, offline cache snapshots, and paired-device management (`INV-2254`).
 *
 * Pairing is the sign-in (`docs/110 §3.2.1`, INV-2345): the token pair the pairing answers is this
 * device's credential for the Mac, kept as an organisation's is — the access token in memory only,
 * the refresh token in the installation's own vault namespace, rotated under the cross-process lock —
 * and every `/api/v1` request and stream of the sessions that follow carries it as a bearer. A
 * refresh goes through the session itself: away from home, the Mac is reachable no other way.
 */
class PersonalMacSessionCoordinator(
    private val store: InstallationStore,
    private val connector: WebSocketRelayConnector,
    private val vault: KeyStoreVault,
    private val lockDirectory: File,
    private val stepUpSigner: StepUpSigner? = null,
    private val clock: () -> Instant = { Instant.now() },
    clockMillis: () -> Long = { System.currentTimeMillis() },
    private val allowLoopbackCandidates: Boolean = false,
    private val upgradeDrainMillis: Long = 5_000L,
) {
    companion object {
        const val PERSONAL_INSTALLATION_ID = "personal-mac"
        private const val PERSONAL_META_TABLE = "personalMeta"
        private const val STEP_UP_KEY_ID_ROW = "stepUpKeyId"
        private const val HOST_STATUS_TABLE = "hostStatus"
        private const val HOST_STATUS_ROW = "latest"
        private const val DEVICES_CACHE_TABLE = "pairedDevices"
        private const val DEVICES_CACHE_ROW = "items"
        private const val PAIRED_REFRESH_TIMEOUT_MS = 8_000L
    }

    private val b64Encoder = Base64.getUrlEncoder().withoutPadding()
    private val b64Decoder = Base64.getUrlDecoder()
    private val sessionLock = Any()
    private var pairingGeneration = 0
    @Volatile private var retired = false

    /** The paired Mac's device credentials (`docs/110 §3.2.1`), with their refresh carried by the relay session. */
    private val tokenManager = OrganisationTokenManager(
        store = store,
        vault = vault,
        lockDirectory = lockDirectory,
        refreshRoundTrip = { _, request -> relayRoundTrip(request) },
        clockMillis = clockMillis,
        sessionKind = InstallationConnection.Kind.PERSONAL_MAC,
    )

    @Volatile
    private var activeSession: ConnectedPhoneSession? = null
    private var activeSessionConnId: String? = null
    private val upgradeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var upgradeJob: Job? = null
    private var lastCandidatesRevision: Int? = null
    private var lastRelayConfigRevision: Int? = null

    private val _state = MutableStateFlow<PersonalMacSessionState>(PersonalMacSessionState.Unpaired)
    val state: StateFlow<PersonalMacSessionState> = _state.asStateFlow()
    private val reconnectMutex = Mutex()

    init {
        restorePersistedState()
    }

    fun restorePersistedState() {
        val personal = store.findPersonalInstallation()
        if (personal == null) {
            _state.value = PersonalMacSessionState.Unpaired
            return
        }
        val offline = runCatching { store.openOfflineStore(personal.id) }.getOrNull()
        val hostStatus = offline?.let { readHostStatus(it) }
        _state.value = when {
            hostStatus != null && hostStatus.sleeping -> {
                store.updatePresence(personal.id, InstallationPresence.HostSleeping(hostStatus.lastSeenAt, hostStatus.reason))
                PersonalMacSessionState.HostSleeping(
                    installationId = personal.id,
                    displayName = personal.displayName,
                    lastSeenAt = hostStatus.lastSeenAt,
                    reason = hostStatus.reason,
                )
            }
            personal.presence is InstallationPresence.HostSleeping -> {
                PersonalMacSessionState.HostSleeping(
                    installationId = personal.id,
                    displayName = personal.displayName,
                    lastSeenAt = personal.presence.lastSeenAt,
                    reason = personal.presence.reason,
                )
            }
            else -> {
                PersonalMacSessionState.Disconnected(
                    installationId = personal.id,
                    displayName = personal.displayName,
                    errorCode = null,
                    lastSeenAt = hostStatus?.lastSeenAt,
                )
            }
        }
    }

    private fun readHostStatus(offline: ConnectionOfflineStore): PersistedHostStatus? {
        try {
            return offline.getJson(HOST_STATUS_TABLE, HOST_STATUS_ROW, PersistedHostStatus.serializer())
        } catch (err: Exception) {
            when (err) {
                is OfflineCacheCorruptedException, is EOFException -> runCatching { offline.resetTable(HOST_STATUS_TABLE) }
                is IllegalArgumentException -> runCatching { offline.deleteRow(HOST_STATUS_TABLE, HOST_STATUS_ROW) }
                else -> throw err
            }
            Logger.getLogger(PersonalMacSessionCoordinator::class.java.name).warning("Invalid cached Mac status; ignoring it")
            return null
        }
    }

    /**
     * Pairs this Android device with a Personal Mac `#fragment` QR URI (`Noise_NK`), registers the
     * isolated connection in [InstallationStore], and immediately connects a persistent `Noise_IK` session.
     */
    suspend fun pairAndConnect(
        qrUri: String,
        displayName: String = "Personal Mac",
        deviceName: String = "Android Phone",
    ): ConnectedPhoneSession {
        // The offer is read first: a bad or expired QR code changes nothing, whatever stands.
        val nowMillis = clock().toEpochMilli()
        val offer = ParsedPairingOffer.parse(qrUri, nowMillis)
        store.findPersonalInstallation()?.let { standing ->
            // A pairing whose credential is gone is paired over; any other stands until it is unpaired.
            if (credential() != Credential.LOST) throw PersonalInstallationAlreadyExistsException()
            retirePairing(standing)
        }

        _state.value = PersonalMacSessionState.Pairing(displayName)
        val deviceKeypair = X25519Keypair.generate()
        // The step-up key goes with the pairing, so the device the Mac signs in can be asked for a proof.
        val registeredStepUp = runCatching {
            stepUpSigner?.registrationKey(StepUpSecurityPolicy.PERSONAL_DEFAULT)
        }.getOrNull()
        val pairResult = try {
            connector.pairPhoneWithOffer(
                offer = offer,
                deviceKeypair = deviceKeypair,
                deviceName = deviceName,
                platform = "android",
                stepUpKeyId = registeredStepUp?.keyId,
                stepUpPublicKey = registeredStepUp?.publicKeySpki?.let { b64Encoder.encodeToString(it) },
            )
        } catch (err: Throwable) {
            _state.value = PersonalMacSessionState.Unpaired
            throw err
        }

        val metadata = PersonalMacPairingMetadata(
            hostPublicKeyBase64Url = b64Encoder.encodeToString(offer.hostPublicKey),
            routeId = offer.routeId,
            directUrls = offer.directUrls,
            deviceId = pairResult.deviceId,
            scopes = pairResult.scopes,
            signedIn = pairResult.tokens != null,
        )
        val connection = InstallationConnection(
            id = PERSONAL_INSTALLATION_ID,
            connId = pairResult.connId,
            kind = InstallationConnection.Kind.PERSONAL_MAC,
            displayName = displayName,
            serverOriginOrRelayUrl = offer.relayUrl,
            needsYouCount = 0,
            personalMetadata = metadata,
            presence = InstallationPresence.Disconnected(),
        )
        try {
            store.addConnection(connection)
            store.savePersonalDeviceKeypair(connection.id, deviceKeypair)
            val offline = store.openOfflineStore(connection.id)
            if (registeredStepUp != null) {
                offline.putText(PERSONAL_META_TABLE, STEP_UP_KEY_ID_ROW, registeredStepUp.keyId)
            } else {
                offline.deleteRow(PERSONAL_META_TABLE, STEP_UP_KEY_ID_ROW)
            }
            store.selectActiveInstallation(connection.id)
            // The pairing answer's token pair is the device's credential; a server before INV-2327 sends none.
            pairResult.tokens?.let { tokens ->
                tokenManager.seedAuthenticatedSession(
                    connectionId = connection.id,
                    accessToken = tokens.accessToken,
                    expiresInSeconds = tokens.expiresInSeconds.toLong(),
                    refreshToken = tokens.refreshToken,
                )
            }
        } catch (err: Throwable) {
            // Nothing half-paired is left for the next QR code to trip over.
            tokenManager.clearMemoryToken(connection.id)
            store.wipeConnection(connection.id)
            _state.value = PersonalMacSessionState.Unpaired
            throw err
        }

        synchronized(sessionLock) { pairingGeneration += 1 }
        return reconnect()
    }

    fun registeredStepUpKeyId(connectionId: String = PERSONAL_INSTALLATION_ID): String? =
        runCatching { store.openOfflineStore(connectionId).getText(PERSONAL_META_TABLE, STEP_UP_KEY_ID_ROW) }.getOrNull()

    /**
     * Reconnects the paired Personal Mac over `Noise_IK` (preferring `_lumenbox._tcp` / explicit direct
     * endpoints before falling back to the encrypted relay).
     */
    suspend fun reconnect(): ConnectedPhoneSession = reconnectMutex.withLock {
        activeBinding()?.session?.takeIf { _state.value is PersonalMacSessionState.Online } ?: connectPairedMac()
    }

    /** Background work must never reconnect to a replacement pairing or disturb an active session. */
    suspend fun reconnectForDevice(connId: String): ApiTransport? = reconnectMutex.withLock {
        if (retired || store.findPersonalInstallation()?.connId != connId) return@withLock null
        if (activeBinding()?.connId != connId) connectPairedMac(expectedConnId = connId)
        activeApiTransport(connId)
    }

    suspend fun reconnectPairedDeviceTransport(connId: String, publishPresence: Boolean = true): ApiTransport? = reconnectMutex.withLock {
        activePairedDeviceTransport(connId)?.let { return@withLock it }
        val pairing = store.findPersonalInstallation()?.takeIf { it.connId == connId } ?: return@withLock null
        if (pairing.personalMetadata?.signedIn != true || credential(pairing) != Credential.BEARER) return@withLock null
        connectPairedMac(expectedConnId = connId, publishPresence = publishPresence)
        activePairedDeviceTransport(connId)
    }

    suspend fun maintainConnection() {
        val initialDelay = 2_000L
        var delayMillis = initialDelay
        while (true) {
            state.first { it.needsReconnect() }
            if (withTimeoutOrNull(delayMillis) { state.first { !it.needsReconnect() } } != null) {
                delayMillis = initialDelay
                continue
            }
            val stillOffline = reconnectMutex.withLock {
                if (!_state.value.needsReconnect()) return@withLock false
                try {
                    connectPairedMac()
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                }
                _state.value.needsReconnect()
            }
            delayMillis = if (stillOffline) (delayMillis * 2).coerceAtMost(30_000L) else initialDelay
        }
    }

    private fun PersonalMacSessionState.needsReconnect(): Boolean =
        this is PersonalMacSessionState.Disconnected || this is PersonalMacSessionState.HostSleeping

    private suspend fun connectPairedMac(expectedConnId: String? = null, publishPresence: Boolean = true): ConnectedPhoneSession {
        if (retired) throw CancellationException()
        val generation = pairingGeneration()
        val personal = store.findPersonalInstallation()
            ?: throw IllegalStateException("No paired personal Mac installation")
        if (expectedConnId != null && personal.connId != expectedConnId) throw CancellationException()
        val metadata = personal.personalMetadata
            ?: throw IllegalStateException("Missing personal Mac pairing metadata")
        val deviceKeypair = store.readPersonalDeviceKeypair(personal.id)
            ?: throw IllegalStateException("Missing device static X25519 key in vault")

        val offline = if (publishPresence) store.openOfflineStore(personal.id) else null
        val previousLastSeen = offline?.let(::readHostStatus)?.lastSeenAt
        _state.value = PersonalMacSessionState.Connecting(personal.id, personal.displayName, previousLastSeen)

        closeActiveSession()
        if (publishPresence) store.updatePresence(personal.id, InstallationPresence.Disconnected(previousLastSeen))

        val hostPub = b64Decoder.decode(metadata.hostPublicKeyBase64Url)
        return try {
            val session = connector.connectPhoneIk(
                hostPublicKey = hostPub,
                deviceKeypair = deviceKeypair,
                relayUrl = personal.serverOriginOrRelayUrl,
                routeId = metadata.routeId,
                directUrls = metadata.directUrls,
                onHostSleeping = { info ->
                    if (publishPresence && store.findById(personal.id)?.connId == personal.connId) onHostSleepingReceived(personal.id, info)
                },
                onDirectCandidates = { notice ->
                    if (publishPresence) onDirectCandidatesReceived(personal.id, personal.connId, generation, notice)
                },
                onRelayConfig = { notice ->
                    if (publishPresence) onRelayConfigReceived(personal.id, personal.connId, generation, notice)
                },
            )
            if (generation != pairingGeneration() || store.findPersonalInstallation()?.connId != personal.connId) {
                session.close()
                throw CancellationException("Personal Mac pairing changed during reconnect")
            }
            synchronized(sessionLock) {
                if (retired || generation != pairingGeneration) {
                    session.close()
                    throw CancellationException()
                }
                activeSession = session
                activeSessionConnId = personal.connId
                lastCandidatesRevision = null
                lastRelayConfigRevision = null
                upgradeJob?.cancel()
                upgradeJob = null
            }
            val nowIso = clock().toString()
            offline?.putJson(
                HOST_STATUS_TABLE,
                HOST_STATUS_ROW,
                PersistedHostStatus.serializer(),
                PersistedHostStatus(sleeping = false, lastSeenAt = nowIso, reason = "online"),
            )
            val presence = when (session.mode) {
                TransportPathMode.DIRECT -> InstallationPresence.OnlineDirect
                TransportPathMode.RELAY -> InstallationPresence.OnlineRelay
            }
            if (publishPresence) store.updatePresence(personal.id, presence)
            _state.value = PersonalMacSessionState.Online(
                installationId = personal.id,
                displayName = personal.displayName,
                deviceId = session.deviceId,
                mode = session.mode,
                selectedUrl = session.selectedUrl,
                scopes = session.scopes,
                connectedAt = nowIso,
            )
            session.mux.onClosed {
                synchronized(sessionLock) {
                    if (activeSession === session) {
                        activeSession = null
                        activeSessionConnId = null
                        if (_state.value is PersonalMacSessionState.Online && store.findById(personal.id)?.connId == personal.connId) {
                            if (publishPresence) store.updatePresence(personal.id, InstallationPresence.Disconnected(nowIso))
                            _state.value = PersonalMacSessionState.Disconnected(
                                installationId = personal.id,
                                displayName = personal.displayName,
                                errorCode = "relay_closed",
                                problem = MacSessionProblem.MAC_DISCONNECTED,
                                lastSeenAt = nowIso,
                            )
                        }
                    }
                }
                session.close()
            }
            session
        } catch (err: Throwable) {
            if (generation != pairingGeneration() || store.findPersonalInstallation()?.connId != personal.connId) throw err
            if (!publishPresence) throw err
            val code = (err as? NoiseRelayException)?.code ?: "connect_failed"
            // Preserve HostSleeping banner if the Mac was known to have suspended and is still asleep!
            val status = offline?.let(::readHostStatus)
            if (status != null && status.sleeping && (code == "host_offline" || code == "relay_closed" || code == "ws_connect_failed")) {
                store.updatePresence(personal.id, InstallationPresence.HostSleeping(status.lastSeenAt, status.reason))
                _state.value = PersonalMacSessionState.HostSleeping(
                    installationId = personal.id,
                    displayName = personal.displayName,
                    lastSeenAt = status.lastSeenAt,
                    reason = status.reason,
                )
            } else {
                store.updatePresence(personal.id, InstallationPresence.Disconnected(status?.lastSeenAt))
                _state.value = PersonalMacSessionState.Disconnected(
                    installationId = personal.id,
                    displayName = personal.displayName,
                    errorCode = code,
                    detail = err.message,
                    lastSeenAt = status?.lastSeenAt,
                )
            }
            throw err
        }
    }

    /**
     * The active session as an [ApiTransport]. When the Mac signed this device in by the pairing, every
     * request carries its bearer, refreshed through the session when it stops working and retried once
     * (`OrganisationTokenManager`, the organisation's rules); a Mac that ends the device, or loses its
     * credential, is forgotten here and the session with it. A server from before the pairing was a
     * sign-in is talked to without a bearer, as before. Null with no session, or nothing to ask with.
     */
    fun activeApiTransport(): ApiTransport? = activeApiTransport(null)

    private fun activeApiTransport(expectedConnId: String?): ApiTransport? {
        val (connId, session, generation) = activeBinding() ?: return null
        if (expectedConnId != null && expectedConnId != connId) return null
        return when (credential()) {
            Credential.UNAVAILABLE -> null
            Credential.NONE -> {
                val legacy = EncryptedRelayTransport.overMux(session.mux)
                ApiTransport { request ->
                    checkPairing(connId)
                    legacy.send(request).also { checkPairing(connId) }
                }
            }
            Credential.LOST -> {
                onPairingLost(generation, connId)
                null
            }
            Credential.BEARER -> {
                val authenticated = boundTransport(connId, session)
                ApiTransport { request ->
                    try {
                        authenticated.send(request)
                    } catch (err: ApiEnvelopeException) {
                        // The token manager wiped the installation, or its credential: the session it was for goes too.
                        if (err.envelope.isAccessRemoved || credential() == Credential.LOST) onPairingLost(generation, connId)
                        throw err
                    } catch (err: OrganisationAuthException) {
                        if (err.problem == AuthProblem.MISSING_REFRESH_TOKEN) onPairingLost(generation, connId)
                        throw err
                    }
                }
            }
        }
    }

    /** Push registration and notification reads belong to one signed-in pairing, never the legacy relay. */
    fun activePairedDeviceTransport(connId: String): ApiTransport? {
        val pairing = store.findPersonalInstallation()?.takeIf { it.connId == connId } ?: return null
        val session = synchronized(sessionLock) {
            activeSession?.takeIf { activeSessionConnId == connId && !it.mux.isClosed }
        } ?: return null
        if (pairing.personalMetadata?.let { it.signedIn && it.deviceId == session.deviceId } != true) return null
        if (credential(pairing) != Credential.BEARER) return null

        val transport = boundTransport(connId, session)
        return ApiTransport { request ->
            try {
                transport.send(request)
            } catch (error: ApiEnvelopeException) {
                if (error.envelope.isAccessRemoved) session.close()
                throw error
            }
        }
    }

    private data class Binding(val connId: String, val session: ConnectedPhoneSession, val generation: Int)

    private fun activeBinding(): Binding? {
        val binding = synchronized(sessionLock) {
            val session = activeSession?.takeUnless { it.mux.isClosed } ?: return null
            Binding(activeSessionConnId ?: return null, session, pairingGeneration)
        }
        return binding.takeIf { store.findPersonalInstallation()?.connId == it.connId }
    }

    private fun checkPairing(connId: String) {
        if (store.findPersonalInstallation()?.connId != connId) throw CancellationException()
    }

    private suspend fun refreshOn(session: ConnectedPhoneSession, request: TransportRequest): TransportResponse =
        withTimeoutOrNull(PAIRED_REFRESH_TIMEOUT_MS) { relayRoundTrip(request, mux = session.mux) }
            ?: throw NoiseRelayException("refresh_timeout", "The paired Mac did not answer the credential refresh")

    private fun boundTransport(connId: String, session: ConnectedPhoneSession) =
        tokenManager.createBoundTransport(
            PERSONAL_INSTALLATION_ID,
            connId,
            refresh = { _, request -> refreshOn(session, request) },
        ) { _, request, headers -> relayRoundTrip(request, headers, session.mux) }

    /**
     * The `events` and conversation streams of the session, opened with the device's bearer as the
     * requests are. A stream the Mac refuses for `access-removed` ends the pairing as a request does.
     */
    fun sseConnector(): LiveSseConnector {
        val (connId, session, generation) = activeBinding() ?: throw CancellationException()
        val streams = LiveSseConnector.overRelayMux(
            authorization = RelayAccessToken { forceRefresh -> accessTokenForStreams(forceRefresh, generation, connId, session) },
            muxProvider = {
                checkPairing(connId)
                session.mux
            },
        )
        return LiveSseConnector { target, path, lastEventId ->
            streams.openSseStream(target, path, lastEventId).onEach { checkPairing(connId) }.catch { err ->
                if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) onPairingLost(generation, connId)
                throw err
            }
        }
    }

    /** Exposes the active authenticated [com.lumenopen.lumenbox.relay.RelayMux] for multiplexed streams. */
    fun activeRelayMux(): com.lumenopen.lumenbox.relay.RelayMux? = activeSession?.mux?.takeUnless { it.isClosed }

    /** How this Mac is talked to, by what the phone holds for it. */
    private enum class Credential { BEARER, NONE, LOST, UNAVAILABLE }

    private fun credential(personal: InstallationConnection? = store.findPersonalInstallation()): Credential = try {
        when {
            personal == null -> Credential.UNAVAILABLE
            store.readRefreshToken(personal.id) != null -> Credential.BEARER
            // It signed this device in, and the credential is gone: nothing can be asked of it until it is paired again.
            personal.personalMetadata?.signedIn == true -> Credential.LOST
            // A Mac from before the pairing was a sign-in, which asks for no bearer.
            else -> Credential.NONE
        }
    } catch (_: VaultReadException) {
        Credential.UNAVAILABLE
    }

    private suspend fun accessTokenForStreams(
        forceRefresh: Boolean, generation: Int, connId: String, session: ConnectedPhoneSession,
    ): String? {
        checkPairing(connId)
        val personal = store.findPersonalInstallation() ?: return null
        return when (credential()) {
            Credential.UNAVAILABLE -> throw java.io.IOException("credential_unavailable")
            Credential.NONE -> null
            Credential.LOST -> {
                onPairingLost(generation, connId)
                throw MacSessionException(MacSessionProblem.PAIRING_CREDENTIAL_LOST)
            }
            Credential.BEARER -> try {
                tokenManager.validAccessToken(personal.id, forceRefresh, connId) { _, request ->
                    refreshOn(session, request)
                }.also { checkPairing(connId) }
            } catch (err: ApiEnvelopeException) {
                if (err.envelope.isAccessRemoved || credential() == Credential.LOST) onPairingLost(generation, connId)
                throw err
            } catch (err: OrganisationAuthException) {
                if (err.problem == AuthProblem.MISSING_REFRESH_TOKEN) onPairingLost(generation, connId)
                throw err
            }
        }
    }

    /** One `/api/v1` call over the live session, as the phone relay carries it (`src/web/phone-relay.ts`). */
    private suspend fun relayRoundTrip(
        request: TransportRequest,
        headers: Map<String, String> = request.headers,
        mux: com.lumenopen.lumenbox.relay.RelayMux? = activeRelayMux(),
    ): TransportResponse {
        if (mux == null) throw NoiseRelayException("relay_offline", "The Mac's relay session is not connected")
        val merged = LinkedHashMap<String, String>(headers)
        request.idempotencyKey?.let { merged["Idempotency-Key"] = it }
        val response = mux.request(
            VirtualHttpRequest(method = request.method, path = request.path, headers = merged, body = request.body),
        )
        return TransportResponse(statusCode = response.status, headers = response.headers, body = response.body)
    }

    /**
     * This phone can no longer be signed in to the Mac: the person removed it (`401 access-removed`), or
     * its credential is gone. Nothing of the pairing is left to reconnect or ask with, so it is forgotten
     * here, and pairing again is the way back.
     */
    private fun onPairingLost(expectedGeneration: Int, connId: String) {
        // A refusal decoded for a pairing that was since unpaired or replaced is not this one's.
        if (expectedGeneration != pairingGeneration()) return
        val current = store.findPersonalInstallation()
        if (current != null && current.connId != connId) return
        closeActiveSession()
        tokenManager.clearMemoryToken(PERSONAL_INSTALLATION_ID)
        // For a removal the token manager wiped it already; for a lost credential it stands until here.
        if (current != null) {
            store.withCurrentDeviceSession(current.id, connId, current.kind) { store.wipeConnection(current.id) }
        }
        synchronized(sessionLock) { pairingGeneration += 1 }
        _state.value = PersonalMacSessionState.Unpaired
    }

    /** Which pairing stands: it changes with every pairing and unpairing. */
    private fun pairingGeneration(): Int = synchronized(sessionLock) { pairingGeneration }

    /** Ends the session, the held token and the installation of a pairing that no longer stands. */
    private fun retirePairing(installation: InstallationConnection) {
        closeActiveSession()
        tokenManager.clearMemoryToken(installation.id)
        store.wipeConnection(installation.id)
        synchronized(sessionLock) { pairingGeneration += 1 }
    }

    /** Saves the latest `Needs you` items into the encrypted offline cache and updates the top-level count. */
    fun cacheInboxItems(items: List<InboxDecisionItem>) {
        val personal = store.findPersonalInstallation() ?: return
        val offline = store.openOfflineStore(personal.id)
        InboxCache.write(offline, items.map { it.wire })
        store.updateNeedsYouCount(personal.id, items.size)
    }

    /** Reads locally cached `Needs you` items while the Mac is asleep or offline (`docs/110 §3.3`). */
    fun readCachedInboxItems(): List<InboxDecisionItem> {
        val personal = store.findPersonalInstallation() ?: return emptyList()
        val offline = runCatching { store.openOfflineStore(personal.id) }.getOrNull() ?: return emptyList()
        return InboxCache.views(offline)
    }

    fun pendingOfflineActionCount(): Int {
        val personal = store.findPersonalInstallation() ?: return 0
        val offline = runCatching { store.openOfflineStore(personal.id) }.getOrNull() ?: return 0
        return offline.pendingOutboundCount()
    }

    /**
     * Lists paired devices from `GET /api/v1/devices` when online (caching in [ConnectionOfflineStore]),
     * or returns the last cached device list when the Mac is asleep/offline.
     */
    suspend fun refreshPairedDevices(): List<PairedDeviceSummary> {
        val personal = store.findPersonalInstallation() ?: return emptyList()
        val currentDeviceId = personal.personalMetadata?.deviceId
        val offline = store.openOfflineStore(personal.id)
        val transport = activeApiTransport()
        if (transport != null && _state.value is PersonalMacSessionState.Online) {
            val response = runCatching {
                transport.send(TransportRequest(method = "GET", path = "/api/v1/devices"))
            }.getOrNull()
            if (response != null && response.statusCode in 200..299) {
                val parsed = parseDevicesPayload(String(response.body, StandardCharsets.UTF_8), currentDeviceId)
                offline.putJson(DEVICES_CACHE_TABLE, DEVICES_CACHE_ROW, ListSerializer(PairedDeviceSummary.serializer()), parsed)
                return parsed
            }
        }
        val cached = offline.getJson(DEVICES_CACHE_TABLE, DEVICES_CACHE_ROW, ListSerializer(PairedDeviceSummary.serializer()))
        if (cached != null) return cached
        return if (currentDeviceId != null) {
            listOf(
                PairedDeviceSummary(
                    id = currentDeviceId,
                    // Neutral placeholder; the app names this phone from resources beside it.
                    name = "Android",
                    platform = "android",
                    isCurrentDevice = true,
                )
            )
        } else {
            emptyList()
        }
    }

    /** Revokes a paired device on the Mac (`DELETE /api/v1/devices/{deviceId}`). */
    suspend fun revokePairedDevice(targetDeviceId: String): Boolean {
        val personal = store.findPersonalInstallation() ?: return false
        val currentDeviceId = personal.personalMetadata?.deviceId
        val transport = activeApiTransport() ?: return false
        val res = transport.send(TransportRequest(method = "DELETE", path = "/api/v1/devices/$targetDeviceId"))
        if (res.statusCode !in 200..299) return false
        if (targetDeviceId == currentDeviceId) {
            unpairLocalMac()
            return true
        }
        val offline = store.openOfflineStore(personal.id)
        val remaining = (offline.getJson(DEVICES_CACHE_TABLE, DEVICES_CACHE_ROW, ListSerializer(PairedDeviceSummary.serializer())) ?: emptyList())
            .filterNot { it.id == targetDeviceId }
        offline.putJson(DEVICES_CACHE_TABLE, DEVICES_CACHE_ROW, ListSerializer(PairedDeviceSummary.serializer()), remaining)
        return true
    }

    /** Removes the Personal Mac pairing locally, wiping its keystore vault entries and encrypted cache. */
    fun unpairLocalMac() {
        store.findPersonalInstallation()?.let { retirePairing(it) }
        closeActiveSession()
        tokenManager.clearMemoryToken(PERSONAL_INSTALLATION_ID)
        synchronized(sessionLock) { pairingGeneration += 1 }
        _state.value = PersonalMacSessionState.Unpaired
    }

    /** Last runtime owner left. In-flight handshakes must not install another connection. */
    fun shutdown() {
        val previous = synchronized(sessionLock) {
            if (retired) return
            retired = true
            pairingGeneration++
            upgradeJob?.cancel()
            upgradeJob = null
            activeSession
        }
        upgradeScope.cancel()
        // Let the normal close listener clear presence while it still knows this session.
        previous?.close()
    }

    /** Re-probes NSD and cached direct candidates when connected via relay (e.g., returning to Wi-Fi). */
    fun triggerDirectUpgrade() {
        val (connId, generation) = synchronized(sessionLock) {
            if (retired) return
            val session = activeSession ?: return
            if (session.mode != TransportPathMode.RELAY || session.mux.isClosed) return
            (activeSessionConnId ?: return) to pairingGeneration
        }
        scheduleDirectUpgrade(PERSONAL_INSTALLATION_ID, connId, generation, emptyList())
    }

    private fun onDirectCandidatesReceived(
        installationId: String,
        connId: String,
        generation: Int,
        notice: DirectCandidatesInfo,
    ) {
        val shouldUpgrade = synchronized(sessionLock) {
            if (retired || generation != pairingGeneration) return
            if (activeSessionConnId != null && activeSessionConnId != connId) return
            val prev = lastCandidatesRevision
            if (prev != null && notice.revision <= prev) return
            lastCandidatesRevision = notice.revision
            activeSession?.mode == TransportPathMode.RELAY
        }
        val validUrls = notice.urls
            .filter { DirectCandidateValidator.isAllowedDirectCandidate(it, allowLoopback = allowLoopbackCandidates) }
            .distinct()
        if (validUrls.isNotEmpty()) {
            store.updatePersonalDirectUrls(installationId, connId, validUrls)
        }
        if (shouldUpgrade && validUrls.isNotEmpty()) {
            scheduleDirectUpgrade(installationId, connId, generation, validUrls)
        }
    }

    private fun onRelayConfigReceived(
        installationId: String,
        connId: String,
        generation: Int,
        notice: com.lumenopen.lumenbox.relay.RelayConfigInfo,
    ) {
        val normalized = when (val url = notice.relayUrl) {
            null -> ""
            else -> normalizedRelayUrl(url, allowLoopback = allowLoopbackCandidates) ?: return
        }
        synchronized(sessionLock) {
            if (retired || generation != pairingGeneration) return
            if (activeSessionConnId != null && activeSessionConnId != connId) return
            val prev = lastRelayConfigRevision
            if (prev != null && notice.revision <= prev) return
            store.updatePersonalRelayUrl(installationId, connId, normalized)
            lastRelayConfigRevision = notice.revision
        }
    }

    internal fun normalizedRelayUrl(raw: String, allowLoopback: Boolean): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || '?' in trimmed || '#' in trimmed) return null
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase()?.trim('[', ']') ?: return null
        if (uri.userInfo != null) return null
        val isLoopback = host == "127.0.0.1" || host == "localhost" || host == "::1"
        if (scheme != "wss" && !(allowLoopback && scheme == "ws" && isLoopback)) return null
        return trimmed.trimEnd('/')
    }

    private fun scheduleDirectUpgrade(
        installationId: String,
        connId: String,
        generation: Int,
        extraUrls: List<String>,
    ) {
        synchronized(sessionLock) {
            if (retired || generation != pairingGeneration) return
            upgradeJob?.cancel()
            upgradeJob = upgradeScope.launch {
                attemptDirectUpgrade(installationId, connId, generation, extraUrls)
            }
        }
    }

    private suspend fun attemptDirectUpgrade(
        installationId: String,
        connId: String,
        generation: Int,
        extraUrls: List<String>,
    ) {
        val standing = synchronized(sessionLock) {
            if (retired || generation != pairingGeneration) return
            val s = activeSession ?: return
            if (activeSessionConnId != connId || s.mode != TransportPathMode.RELAY || s.mux.isClosed) return
            s
        }
        val personal = store.findPersonalInstallation()?.takeIf { it.id == installationId && it.connId == connId } ?: return
        val metadata = personal.personalMetadata ?: return
        val deviceKeypair = store.readPersonalDeviceKeypair(personal.id) ?: return
        val hostPub = b64Decoder.decode(metadata.hostPublicKeyBase64Url)

        val directSession = runCatching {
            connector.connectDirectOnly(
                hostPublicKey = hostPub,
                deviceKeypair = deviceKeypair,
                routeId = metadata.routeId,
                directUrls = metadata.directUrls,
                extraDirectUrls = extraUrls,
                onHostSleeping = { info ->
                    if (store.findById(personal.id)?.connId == personal.connId) onHostSleepingReceived(personal.id, info)
                },
                onDirectCandidates = { notice ->
                    onDirectCandidatesReceived(personal.id, personal.connId, generation, notice)
                },
                onRelayConfig = { notice ->
                    onRelayConfigReceived(personal.id, personal.connId, generation, notice)
                },
            )
        }.getOrNull() ?: return

        val swapped = synchronized(sessionLock) {
            if (retired || generation != pairingGeneration || activeSession !== standing || activeSessionConnId != connId) {
                false
            } else if (store.findPersonalInstallation()?.connId != connId) {
                false
            } else {
                activeSession = directSession
                lastCandidatesRevision = null
                lastRelayConfigRevision = null
                true
            }
        }
        if (!swapped) {
            directSession.close()
            return
        }

        val nowIso = clock().toString()
        store.updatePresence(personal.id, InstallationPresence.OnlineDirect)
        _state.value = PersonalMacSessionState.Online(
            installationId = personal.id,
            displayName = personal.displayName,
            deviceId = directSession.deviceId,
            mode = TransportPathMode.DIRECT,
            selectedUrl = directSession.selectedUrl,
            scopes = directSession.scopes,
            connectedAt = nowIso,
        )
        directSession.mux.onClosed {
            synchronized(sessionLock) {
                if (activeSession === directSession) {
                    activeSession = null
                    activeSessionConnId = null
                    if (_state.value is PersonalMacSessionState.Online && store.findById(personal.id)?.connId == personal.connId) {
                        store.updatePresence(personal.id, InstallationPresence.Disconnected(nowIso))
                        _state.value = PersonalMacSessionState.Disconnected(
                            installationId = personal.id,
                            displayName = personal.displayName,
                            errorCode = "relay_closed",
                            problem = MacSessionProblem.MAC_DISCONNECTED,
                            lastSeenAt = nowIso,
                        )
                    }
                }
            }
            directSession.close()
        }

        if (upgradeDrainMillis > 0L) delay(upgradeDrainMillis)
        standing.close()
    }

    fun closeActiveSession() {
        val prev = synchronized(sessionLock) {
            upgradeJob?.cancel()
            upgradeJob = null
            val s = activeSession
            activeSession = null
            activeSessionConnId = null
            s
        }
        prev?.close()
    }

    private fun onHostSleepingReceived(installationId: String, info: HostSleepingInfo) {
        val personal = store.findById(installationId) ?: return
        val lastSeen = info.at.ifBlank { clock().toString() }
        val reason = info.reason.ifBlank { "suspend" }
        runCatching {
            store.openOfflineStore(installationId).putJson(
                HOST_STATUS_TABLE,
                HOST_STATUS_ROW,
                PersistedHostStatus.serializer(),
                PersistedHostStatus(sleeping = true, lastSeenAt = lastSeen, reason = reason),
            )
        }
        store.updatePresence(installationId, InstallationPresence.HostSleeping(lastSeen, reason))
        _state.value = PersonalMacSessionState.HostSleeping(
            installationId = installationId,
            displayName = personal.displayName,
            lastSeenAt = lastSeen,
            reason = reason,
        )
    }

    private fun parseDevicesPayload(rawJson: String, currentDeviceId: String?): List<PairedDeviceSummary> {
        val root = runCatching { LumenBoxJson.default.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return emptyList()
        val items = root["items"]?.jsonArray ?: return emptyList()
        return items.mapNotNull { elem ->
            val obj: JsonObject = runCatching { elem.jsonObject }.getOrNull() ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: id
            val platform = obj["platform"]?.jsonPrimitive?.contentOrNull ?: "unknown"
            val lastSeenAt = obj["lastSeenAt"]?.jsonPrimitive?.contentOrNull
            PairedDeviceSummary(
                id = id,
                name = name,
                platform = platform,
                lastSeenAt = lastSeenAt,
                isCurrentDevice = id == currentDeviceId,
            )
        }
    }
}
