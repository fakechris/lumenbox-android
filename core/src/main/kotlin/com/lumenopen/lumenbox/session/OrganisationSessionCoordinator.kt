package com.lumenopen.lumenbox.session

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OAuthExchangeOutcome
import com.lumenopen.lumenbox.auth.OAuthProviderDescriptor
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.auth.OrganisationServerDiscovery
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PendingPkceSession
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.auth.organisationDeviceConnectionId
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.InstallationMode
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.contract.installationMode
import com.lumenopen.lumenbox.conversation.isoInstant
import com.lumenopen.lumenbox.generated.models.DevicePage
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.generated.models.Me
import com.lumenopen.lumenbox.inbox.InboxCache
import com.lumenopen.lumenbox.pairing.PairingCodeAnswer
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import com.lumenopen.lumenbox.security.StepUpSecurityPolicy
import com.lumenopen.lumenbox.security.StepUpSigner
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationPresence
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.KeyStoreVault
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class OrganisationDiscoveryError { Address, Server, AccessDenied, MissingEndpoint, Providers, Certificate, Network, Other }

private fun discoveryHttpError(status: Int?) = when (status) {
    401, 403 -> OrganisationDiscoveryError.AccessDenied
    404, 405 -> OrganisationDiscoveryError.MissingEndpoint
    else -> OrganisationDiscoveryError.Other
}

internal fun organisationDiscoveryError(error: Throwable): OrganisationDiscoveryError = when (error) {
    is OrganisationAuthException -> when (error.problem) {
        AuthProblem.EMPTY_SERVER_ADDRESS,
        AuthProblem.MALFORMED_SERVER_ADDRESS,
        AuthProblem.SERVER_ADDRESS_MISSING_SCHEME,
        AuthProblem.SERVER_ADDRESS_MISSING_HOST,
        AuthProblem.SERVER_ADDRESS_WITH_CREDENTIALS,
        AuthProblem.HTTPS_REQUIRED -> OrganisationDiscoveryError.Address
        AuthProblem.NOT_ORGANISATION_SERVER -> OrganisationDiscoveryError.Server
        AuthProblem.NO_OAUTH_PROVIDERS -> OrganisationDiscoveryError.Providers
        AuthProblem.REQUEST_FAILED_HTTP -> discoveryHttpError(error.httpStatus)
        else -> OrganisationDiscoveryError.Other
    }
    is SSLException -> OrganisationDiscoveryError.Certificate
    is IOException -> OrganisationDiscoveryError.Network
    is SerializationException -> OrganisationDiscoveryError.Server
    is ApiEnvelopeException -> discoveryHttpError(error.statusCode)
    else -> OrganisationDiscoveryError.Other
}

/** Why a scanned sign-in code did not sign this phone in, one case for each thing the person can do next. */
enum class OrganisationPairingError { CodeNotAccepted, AccessRemoved, TooManyTries, Server, Certificate, Network, Other }

/** The server decides about the code; this only names its answer. Expired, used and unknown are one answer there. */
internal fun organisationPairingError(error: Throwable): OrganisationPairingError =
    when ((error as? ApiEnvelopeException)?.envelope?.code) {
        "pairing-code-invalid" -> OrganisationPairingError.CodeNotAccepted
        "access-removed" -> OrganisationPairingError.AccessRemoved
        "sign-in-limited" -> OrganisationPairingError.TooManyTries
        else -> when (organisationDiscoveryError(error)) {
            OrganisationDiscoveryError.Server -> OrganisationPairingError.Server
            OrganisationDiscoveryError.Certificate -> OrganisationPairingError.Certificate
            OrganisationDiscoveryError.Network -> OrganisationPairingError.Network
            else -> OrganisationPairingError.Other
        }
    }

sealed interface OrganisationOnboardingState {
    data object Idle : OrganisationOnboardingState
    data class Discovering(val serverUrl: String) : OrganisationOnboardingState
    data class ProvidersReady(
        val discovery: OrganisationServerDiscovery,
    ) : OrganisationOnboardingState

    data class AwaitingBrowserCallback(
        val pending: PendingPkceSession,
    ) : OrganisationOnboardingState

    data class ExchangingCode(val organisationName: String) : OrganisationOnboardingState

    data class AskedToJoin(
        val organisationName: String,
        val serverOrigin: String,
        val message: String?,
    ) : OrganisationOnboardingState

    /**
     * A sign-in step that failed, as the reason core names it (`INV-2764`): null when the failure was
     * not one of the sign-in problems (the app has its generic words for that), with the reason's own
     * detail for the words that fill it.
     */
    data class Failed(
        val problem: AuthProblem?,
        val argument: String? = null,
        val httpStatus: Int? = null,
    ) : OrganisationOnboardingState
    data class DiscoveryFailed(val error: OrganisationDiscoveryError) : OrganisationOnboardingState
    data class PairingFailed(val error: OrganisationPairingError) : OrganisationOnboardingState
    data object LoginRequestExpired : OrganisationOnboardingState
}

/**
 * Coordinates multi-organisation OAuth 2.0 + PKCE (`S256`) sign-in, `asked_to_join` pending activation,
 * rotating token management, device listing/revocation, and `401 access-removed` remote wipe (`INV-2255`).
 */
class OrganisationSessionCoordinator(
    private val store: InstallationStore,
    private val vault: KeyStoreVault,
    private val oauthClient: PkceOAuthClient,
    private val tokenManager: OrganisationTokenManager,
    private val stepUpSigner: StepUpSigner? = null,
    private val authenticatedRoundTrip: suspend (
        baseOrigin: String,
        request: TransportRequest,
        headers: Map<String, String>,
    ) -> TransportResponse = ::defaultHttpsRoundTrip,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    /** What this phone is called while it waits to be let in; a sign-in with a person at it is told its name. */
    private val waitingDeviceName: String = "Android Phone",
) {
    companion object {
        private const val PENDING_OAUTH_NAMESPACE = "oauth.pkce.pending"
        private const val PENDING_OAUTH_KEY = "sessionJson"
        private const val PENDING_IDEMPOTENCY_KEY = "exchangeIdempotencyKey"
        private const val META_TABLE = "orgMeta"
        private const val DEVICE_ID_ROW = "selfDeviceId"
        private const val STEP_UP_KEY_ID_ROW = "stepUpKeyId"
        private const val DEVICES_TABLE = "orgDevices"
        private const val DEVICES_ROW = "items"
        /** `DevicePairing.deviceName`, as the contract bounds it. */
        private const val DEVICE_NAME_MAX = 60

        suspend fun defaultHttpsRoundTrip(
            baseOrigin: String,
            request: TransportRequest,
            headers: Map<String, String> = request.headers,
        ): TransportResponse = withContext(Dispatchers.IO) {
            val trimmed = baseOrigin.trimEnd('/')
            val conn = (URI.create("$trimmed${request.path}").toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = request.method.uppercase()
                connectTimeout = 10_000
                readTimeout = request.readTimeoutMillis
                useCaches = false
                instanceFollowRedirects = false
                headers
                    .filterKeys { !it.equals("cookie", ignoreCase = true) }
                    .forEach { (k, v) -> setRequestProperty(k, v) }
                if (request.body != null) {
                    doOutput = true
                    outputStream.use { it.write(request.body) }
                }
            }
            try {
                val code = conn.responseCode
                val stream = if (code in 200..399) conn.inputStream else conn.errorStream
                val body = stream?.use { it.readBytes() } ?: ByteArray(0)
                val responseHeaders = conn.headerFields
                    .filterKeys { it != null }
                    .mapKeys { it.key!!.lowercase() }
                    .mapValues { it.value.firstOrNull().orEmpty() }
                TransportResponse(code, responseHeaders, body)
            } finally {
                conn.disconnect()
            }
        }
    }

    private val _onboardingState = MutableStateFlow<OrganisationOnboardingState>(OrganisationOnboardingState.Idle)
    val onboardingState: StateFlow<OrganisationOnboardingState> = _onboardingState.asStateFlow()

    /** The sign-in that waits for an Admin, if one does. */
    val joining = JoinWaiting(vault, store.joinCheck, { store.findById(it) != null }) { wait, key -> askWhetherLetIn(wait, key) }

    /** Lookups of sign-in options begun so far: the last one is the one the state speaks of. */
    private val lookups = AtomicInteger()

    init {
        loadPendingPkce()?.let { saved ->
            if (clockMillis() <= saved.expiresAtEpochMillis) {
                _onboardingState.value = OrganisationOnboardingState.AwaitingBrowserCallback(saved)
            } else {
                clearPendingPkce()
            }
        }
    }

    fun resetOnboarding() {
        _onboardingState.value = OrganisationOnboardingState.Idle
    }

    suspend fun discoverProviders(serverUrl: String): List<OAuthProviderDescriptor> {
        val lookup = lookups.incrementAndGet()
        _onboardingState.value = OrganisationOnboardingState.Discovering(serverUrl)
        return try {
            val discovery = oauthClient.discoverServer(serverUrl)
            _onboardingState.value = OrganisationOnboardingState.ProvidersReady(discovery)
            discovery.providers
        } catch (err: CancellationException) {
            // The screen that asked is gone: nobody is looking any more, unless another has begun since.
            if (lookup == lookups.get() && _onboardingState.value is OrganisationOnboardingState.Discovering) {
                _onboardingState.value = OrganisationOnboardingState.Idle
            }
            throw err
        } catch (err: Exception) {
            _onboardingState.value = OrganisationOnboardingState.DiscoveryFailed(organisationDiscoveryError(err))
            throw err
        }
    }

    /**
     * Starts OAuth 2.0 + PKCE (`S256`) for [providerId], persists the pending PKCE verifier/state
     * across Custom Tabs activity recreation, and returns the authorization URL to launch in Custom Tabs.
     */
    suspend fun beginCustomTabsSignIn(
        discovery: OrganisationServerDiscovery,
        providerId: String,
    ): String {
        return try {
            val pending = oauthClient.startPkceAuthorization(
                discovery = discovery,
                providerId = providerId,
                nowEpochMillis = clockMillis(),
            )
            savePendingPkce(pending)
            _onboardingState.value = OrganisationOnboardingState.AwaitingBrowserCallback(pending)
            pending.authorizationUrl
        } catch (err: CancellationException) {
            throw err
        } catch (err: Throwable) {
            val failure = err as? OrganisationAuthException
            _onboardingState.value = OrganisationOnboardingState.Failed(failure?.problem, failure?.argument, failure?.httpStatus)
            throw err
        }
    }

    /**
     * Handles the pending sign-in's exact return URI from Custom Tabs:
     * - Exchanges PKCE code + hardware `StepUpProof` SPKI public key;
     * - Transitions to [OrganisationOnboardingState.AskedToJoin] if awaiting admin activation;
     * - Otherwise creates/updates the isolated `ORGANISATION` installation, stores the rotating
     *   refresh token in hardware vault, holds the 15-minute access token in memory, and activates it.
     */
    suspend fun handleOAuthCallback(
        callbackUriString: String,
        deviceName: String = "Android Phone",
    ): OAuthExchangeOutcome {
        val pending = loadPendingPkce() ?: run {
            _onboardingState.value = OrganisationOnboardingState.LoginRequestExpired
            throw OrganisationAuthException(AuthProblem.NO_PENDING_SIGN_IN)
        }
        _onboardingState.value = OrganisationOnboardingState.ExchangingCode(pending.organisationDisplayName)

        val idempotencyKey = vault.read(PENDING_OAUTH_NAMESPACE, PENDING_IDEMPOTENCY_KEY)
            ?.takeIf { it.isNotEmpty() }
            ?.let { String(it, StandardCharsets.UTF_8) }
            ?: UUID.randomUUID().toString().also {
                vault.write(PENDING_OAUTH_NAMESPACE, PENDING_IDEMPOTENCY_KEY, it.toByteArray(StandardCharsets.UTF_8))
            }

        val registeredStepUp = runCatching {
            stepUpSigner?.registrationKey(StepUpSecurityPolicy.ORGANISATION_DEFAULT)
        }.getOrNull()

        val outcome = try {
            oauthClient.completePkceCallback(
                pending = pending,
                callbackUriString = callbackUriString,
                deviceName = deviceName,
                stepUpKeyId = registeredStepUp?.keyId,
                stepUpPublicKeySpki = registeredStepUp?.publicKeySpki,
                idempotencyKey = idempotencyKey,
                nowEpochMillis = clockMillis(),
            )
        } catch (err: CancellationException) {
            throw err
        } catch (err: Throwable) {
            clearPendingPkce()
            val failure = err as? OrganisationAuthException
            _onboardingState.value = when (failure?.problem) {
                AuthProblem.PKCE_EXPIRED, AuthProblem.OAUTH_STATE_MISMATCH -> OrganisationOnboardingState.LoginRequestExpired
                else -> OrganisationOnboardingState.Failed(failure?.problem, failure?.argument, failure?.httpStatus)
            }
            throw err
        }

        clearPendingPkce()
        adopt(
            outcome = outcome,
            origin = pending.normalizedOrigin,
            organisationName = pending.organisationDisplayName,
            redactLockScreenNotifications = pending.redactLockScreenNotifications,
            stepUpKeyId = registeredStepUp?.keyId,
        )
        return outcome
    }

    /** What a scanned sign-in code is, as its server says it: nothing is spent, kept, or shown as under way. */
    suspend fun describeCode(offer: QrScanOutcome.OrganisationOffer): PairingCodeAnswer =
        oauthClient.describePairingCode(offer.serverUrl, offer.code)

    /**
     * Signs in with the one-time code a signed-in page showed ([QrScanOutcome.OrganisationOffer]), once the
     * person confirmed the server. The code is spent by the server's answer, so from the request on the
     * sign-in is finished whatever happens to the screen that asked for it. One at a time on this phone,
     * also when turning it gave the next screen a coordinator of its own: another code the person confirms
     * meanwhile waits for this one, and the code confirmed last is the one that stays signed in.
     */
    suspend fun signInWithCode(
        offer: QrScanOutcome.OrganisationOffer,
        deviceName: String,
    ): OAuthExchangeOutcome {
        val exchanging = OrganisationOnboardingState.ExchangingCode(hostOf(offer.serverUrl))
        val shown = _onboardingState.value !is OrganisationOnboardingState.ExchangingCode
        if (shown) _onboardingState.value = exchanging
        try {
            store.codeSignIn.lock()
        } catch (err: CancellationException) {
            if (shown) _onboardingState.value = OrganisationOnboardingState.Idle
            throw err
        }
        return try {
            _onboardingState.value = exchanging
            exchangeCode(offer, deviceName)
        } finally {
            store.codeSignIn.unlock()
        }
    }

    private suspend fun exchangeCode(offer: QrScanOutcome.OrganisationOffer, deviceName: String): OAuthExchangeOutcome {
        // A browser sign-in left open before this one; a newer one is not this sign-in's to end.
        val superseded = loadPendingPkce()
        return try {
            val origin = oauthClient.normalizeOrganisationOrigin(offer.serverUrl)
            // Before the code leaves the phone: a server that cannot be reached, or is no organisation's, spends nothing.
            // A mode this app does not know is not sent a code either: only discovery is that lenient.
            val mode = oauthClient.readOrganisationMeta(origin).installationMode
            if (mode !is OpenEnum.Known || mode.value != InstallationMode.ORGANISATION) {
                throw OrganisationAuthException(AuthProblem.NOT_ORGANISATION_SERVER, argument = mode.rawValue)
            }
            withContext(NonCancellable) {
                val stepUp = runCatching {
                    stepUpSigner?.registrationKey(StepUpSecurityPolicy.ORGANISATION_DEFAULT)
                }.getOrNull()
                val idempotencyKey = UUID.randomUUID().toString()
                suspend fun pair() = oauthClient.completePairing(
                    origin = origin,
                    organisationName = hostOf(origin),
                    code = offer.code,
                    deviceName = deviceName.take(DEVICE_NAME_MAX),
                    stepUpKeyId = stepUp?.keyId,
                    stepUpPublicKeySpki = stepUp?.publicKeySpki,
                    idempotencyKey = idempotencyKey,
                )
                // An answer lost on the way: the same key is answered the same sign-in, for 30 seconds.
                val outcome = try { pair() } catch (_: IOException) { pair() }
                if (superseded != null && loadPendingPkce() == superseded) clearPendingPkce()
                adopt(
                    outcome = outcome,
                    origin = origin,
                    organisationName = hostOf(origin),
                    redactLockScreenNotifications = false,
                    stepUpKeyId = stepUp?.keyId,
                )
                outcome
            }
        } catch (err: CancellationException) {
            _onboardingState.value = OrganisationOnboardingState.Idle
            throw err
        } catch (err: Exception) {
            _onboardingState.value = OrganisationOnboardingState.PairingFailed(organisationPairingError(err))
            throw err
        }
    }

    // The contract's `Installation` names the mode and nothing else; the origin's host is the name.
    private fun hostOf(origin: String): String = runCatching { URI(origin).host }.getOrNull() ?: origin

    /**
     * Asks about the wait with no page of it open, as the app comes to the front. Not while this phone is signed in
     * to the same organisation as somebody else: the sign-in would take that account's place with nobody asked. The
     * waiting page, once opened, does.
     */
    suspend fun checkJoiningInBackground() {
        joining.catchUp()
        val wait = (joining.state.value as? JoinState.Waiting)?.wait ?: return
        if (store.findById(deriveOrganisationConnectionId(wait.origin)) == null) joining.check()
    }

    private suspend fun askWhetherLetIn(wait: JoinWait, idempotencyKey: String): JoinState.LetIn? {
        val stepUp = runCatching {
            stepUpSigner?.registrationKey(StepUpSecurityPolicy.ORGANISATION_DEFAULT)
        }.getOrNull()
        val connectionId = deriveOrganisationConnectionId(wait.origin)
        val sessionBefore = store.findById(connectionId)?.connId
        val outcome = oauthClient.checkJoin(
            origin = wait.origin,
            organisationName = wait.organisationName,
            waitToken = wait.token,
            deviceName = waitingDeviceName.take(DEVICE_NAME_MAX),
            stepUpKeyId = stepUp?.keyId,
            stepUpPublicKeySpki = stepUp?.publicKeySpki,
            idempotencyKey = idempotencyKey,
        )
        if (outcome !is OAuthExchangeOutcome.Authenticated) return null
        return store.replacingDeviceSession {
            // The person signed in here themselves while the question was out: the later sign-in stays. Only this
            // phone knows which came last on it; to the server both are good.
            val session = store.findById(connectionId)?.connId
            if ((session != null && session != sessionBefore) || joining.askedAgainSince(wait)) return@replacingDeviceSession null
            adopt(
                outcome = outcome,
                origin = wait.origin,
                organisationName = wait.organisationName,
                redactLockScreenNotifications = false,
                stepUpKeyId = stepUp?.keyId,
                // The person may be in the middle of something in another account.
                select = false,
            )
            JoinState.LetIn(wait.organisationName, connectionId)
        }
    }

    private fun adopt(
        outcome: OAuthExchangeOutcome,
        origin: String,
        organisationName: String,
        redactLockScreenNotifications: Boolean,
        stepUpKeyId: String?,
        select: Boolean = true,
    ) {
        // A wait that was answered is told by its own answer.
        if (select) joining.settled(origin)
        when (outcome) {
            is OAuthExchangeOutcome.AskedToJoin -> {
                outcome.wait?.let {
                    joining.begin(
                        JoinWait(origin, outcome.organisationName, outcome.message, it.token, it.checkAgainInSeconds.coerceIn(1, 3_600)),
                    )
                }
                _onboardingState.value = OrganisationOnboardingState.AskedToJoin(
                    organisationName = outcome.organisationName,
                    serverOrigin = origin,
                    message = outcome.message,
                )
            }
            // One step: another sign-in to this organisation is replaced by all of this one, or replaces all of it.
            is OAuthExchangeOutcome.Authenticated -> store.replacingDeviceSession {
                val connectionId = deriveOrganisationConnectionId(origin)
                val connection = InstallationConnection(
                    id = connectionId,
                    connId = outcome.connId,
                    kind = InstallationConnection.Kind.ORGANISATION,
                    displayName = organisationName,
                    serverOriginOrRelayUrl = origin,
                    needsYouCount = store.findById(connectionId)?.needsYouCount ?: 0,
                    redactLockScreenNotifications = redactLockScreenNotifications,
                    presence = InstallationPresence.OnlineDirect,
                )
                store.addConnection(connection)
                tokenManager.seedAuthenticatedSession(
                    connectionId = connectionId,
                    accessToken = outcome.accessToken,
                    expiresInSeconds = outcome.expiresInSeconds,
                    refreshToken = outcome.refreshToken,
                )
                val offline = store.openOfflineStore(connectionId)
                offline.putText(META_TABLE, DEVICE_ID_ROW, outcome.deviceId)
                if (stepUpKeyId != null) {
                    offline.putText(META_TABLE, STEP_UP_KEY_ID_ROW, stepUpKeyId)
                } else {
                    offline.deleteRow(META_TABLE, STEP_UP_KEY_ID_ROW)
                }
                if (select) {
                    store.selectActiveInstallation(connectionId)
                    _onboardingState.value = OrganisationOnboardingState.Idle
                }
            }
        }
    }

    fun registeredStepUpKeyId(connectionId: String): String? =
        runCatching { store.openOfflineStore(connectionId).getText(META_TABLE, STEP_UP_KEY_ID_ROW) }.getOrNull()

    fun transportForOrganisation(connectionId: String, sessionId: String? = null): ApiTransport {
        val device = sessionId ?: store.findById(connectionId)?.connId
            ?: return ApiTransport { throw OrganisationAuthException(AuthProblem.CONNECTION_MISSING) }
        return tokenManager.createAuthenticatedTransport(connectionId, device, roundTrip = authenticatedRoundTrip)
    }

    suspend fun fetchMemberName(connectionId: String, sessionId: String): String? {
        fun isCurrentSession() = store.findById(connectionId)?.connId == sessionId
        if (!isCurrentSession()) return null

        val transport = tokenManager.createAuthenticatedTransport(connectionId, sessionId, authenticatedRoundTrip)
        val response = transport.send(TransportRequest(method = "GET", path = "/api/v1/me"))
        currentCoroutineContext().ensureActive()
        if (!isCurrentSession()) return null
        if (response.statusCode == 401) throw OrganisationAuthException(AuthProblem.REFRESH_DENIED_HTTP, httpStatus = 401)
        if (response.statusCode !in 200..299) return null
        val member = LumenBoxJson.default.decodeFromString(Me.serializer(), String(response.body, StandardCharsets.UTF_8))
        if (organisationDeviceConnectionId(member.credential.id) != sessionId) return null
        return member.name.takeIf { it.isNotBlank() }
    }

    fun sseConnectorForOrganisation(connectionId: String): com.lumenopen.lumenbox.conversation.LiveSseConnector =
        com.lumenopen.lumenbox.conversation.LiveSseConnector.overOrganisationHttps(
            connectionId = connectionId,
            store = store,
            tokenManager = tokenManager,
        )

    fun desktopStreamOpenerForOrganisation(connectionId: String): com.lumenopen.lumenbox.desktop.DesktopBinaryStreamOpener =
        com.lumenopen.lumenbox.desktop.DesktopBinaryStreamOpener.overWebSocket(
            serverOriginProvider = {
                store.findById(connectionId)?.serverOriginOrRelayUrl
                    ?: throw IllegalStateException("Organisation connection $connectionId missing")
            },
        )

    fun readCachedInboxItems(connectionId: String): List<InboxDecisionItem> {
        val offline = runCatching { store.openOfflineStore(connectionId) }.getOrNull() ?: return emptyList()
        return InboxCache.views(offline)
    }

    suspend fun refreshInbox(connectionId: String): List<InboxDecisionItem> {
        val transport = transportForOrganisation(connectionId)
        // `InboxPage { items: [InboxItem], nextCursor? }`, kept as the server sent it — through
        // `reading`, so that a card taken out of the cache while this was out is not put back (`INV-2584`).
        val items = InboxCache.reading(
            connectionId,
            offline = store.openOfflineStore(connectionId),
            cache = { kept, _ -> InboxCache.write(store.openOfflineStore(connectionId), kept) },
        ) {
            val res = transport.send(
                TransportRequest(
                    method = "GET",
                    path = "/api/v1/inbox",
                    headers = mapOf("Accept" to "application/json"),
                )
            )
            if (res.statusCode !in 200..299) return@reading null
            LumenBoxJson.default.decodeFromString(InboxPage.serializer(), String(res.body, StandardCharsets.UTF_8)).items
        } ?: return readCachedInboxItems(connectionId)
        store.updateNeedsYouCount(connectionId, items.size)
        store.updatePresence(connectionId, InstallationPresence.OnlineDirect)
        return items.map { InboxDecisionItem.from(it) }
    }

    suspend fun listDevices(connectionId: String): List<PairedDeviceSummary> {
        val offline = runCatching { store.openOfflineStore(connectionId) }.getOrNull() ?: return emptyList()
        val selfDeviceId = offline.getText(META_TABLE, DEVICE_ID_ROW)
        val transport = transportForOrganisation(connectionId)
        val res = runCatching {
            transport.send(
                TransportRequest(
                    method = "GET",
                    path = "/api/v1/devices",
                    headers = mapOf("Accept" to "application/json"),
                )
            )
        }.getOrElse { err ->
            if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) throw err
            null
        }
        if (res != null && res.statusCode in 200..299) {
            val parsed = LumenBoxJson.default.decodeFromString(DevicePage.serializer(), String(res.body, StandardCharsets.UTF_8)).items.map {
            // `Device { id, name, platform, lastUsedAt?, current, … }`: `current` is the server's word for this device.
            PairedDeviceSummary(
                id = it.id,
                name = it.name,
                platform = it.platform,
                lastSeenAt = it.lastUsedAt?.isoInstant(),
                isCurrentDevice = it.current || it.id == selfDeviceId,
            )
        }
            offline.putJson(DEVICES_TABLE, DEVICES_ROW, ListSerializer(PairedDeviceSummary.serializer()), parsed)
            return parsed
        }
        return offline.getJson(DEVICES_TABLE, DEVICES_ROW, ListSerializer(PairedDeviceSummary.serializer()))
            ?: emptyList()
    }

    suspend fun revokeDevice(connectionId: String, targetDeviceId: String): Boolean {
        val offline = runCatching { store.openOfflineStore(connectionId) }.getOrNull() ?: return false
        val selfDeviceId = offline.getText(META_TABLE, DEVICE_ID_ROW)
        val res = transportForOrganisation(connectionId).send(
            TransportRequest(method = "DELETE", path = "/api/v1/devices/$targetDeviceId")
        )
        if (res.statusCode !in 200..299) return false
        if (targetDeviceId == selfDeviceId) {
            signOutLocally(connectionId)
            return true
        }
        val remaining = (offline.getJson(DEVICES_TABLE, DEVICES_ROW, ListSerializer(PairedDeviceSummary.serializer())) ?: emptyList())
            .filterNot { it.id == targetDeviceId }
        offline.putJson(DEVICES_TABLE, DEVICES_ROW, ListSerializer(PairedDeviceSummary.serializer()), remaining)
        return true
    }

    suspend fun signOut(connectionId: String) {
        if (store.findById(connectionId) != null) {
            runCatching {
                transportForOrganisation(connectionId).send(
                    TransportRequest(method = "POST", path = "/api/v1/auth/logout")
                )
            }
        }
        signOutLocally(connectionId)
    }

    fun signOutLocally(connectionId: String) {
        tokenManager.clearMemoryToken(connectionId)
        store.wipeConnection(connectionId)
    }

    fun deriveOrganisationConnectionId(normalizedOrigin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalizedOrigin.toByteArray(StandardCharsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "org-$digest"
    }

    private fun savePendingPkce(pending: PendingPkceSession) {
        val bytes = LumenBoxJson.default.encodeToString(PendingPkceSession.serializer(), pending)
            .toByteArray(StandardCharsets.UTF_8)
        vault.write(PENDING_OAUTH_NAMESPACE, PENDING_OAUTH_KEY, bytes)
        vault.write(PENDING_OAUTH_NAMESPACE, PENDING_IDEMPOTENCY_KEY, ByteArray(0))
    }

    private fun loadPendingPkce(): PendingPkceSession? {
        val raw = vault.read(PENDING_OAUTH_NAMESPACE, PENDING_OAUTH_KEY) ?: return null
        if (raw.isEmpty()) return null
        return runCatching {
            LumenBoxJson.default.decodeFromString(
                PendingPkceSession.serializer(),
                String(raw, StandardCharsets.UTF_8),
            )
        }.getOrNull()
    }

    private fun clearPendingPkce() {
        vault.deleteNamespace(PENDING_OAUTH_NAMESPACE)
    }
}
