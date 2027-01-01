package com.lumenopen.lumenbox.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.lumenopen.lumenbox.app.security.AndroidKeyStoreVault
import com.lumenopen.lumenbox.app.security.AndroidKeystoreStepUpSigner
import com.lumenopen.lumenbox.app.security.DeviceAuthCapabilityProbe
import com.lumenopen.lumenbox.app.ui.defaultDeviceName
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.pairing.PairingCodeAnswer
import com.lumenopen.lumenbox.relay.ParsedPairingOffer
import com.lumenopen.lumenbox.relay.WebSocketRelayConnector
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.session.PersonalMacSessionCoordinator
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.PersonalInstallationAlreadyExistsException
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.io.File
import java.util.Base64
import java.util.UUID

/** Activities and background jobs borrow the same sessions for as long as their lifetimes overlap. */
internal class SessionRuntime private constructor(private val app: Context) {
    val store = AppInstallationStore.get(app)
    private val vault = AndroidKeyStoreVault(app)
    private val locks = File(app.noBackupFilesDir, "locks")
    val signer = runCatching {
        AndroidKeystoreStepUpSigner(capabilityProbe = { DeviceAuthCapabilityProbe.probe(app) })
    }.getOrNull()
    private val personalSessions = mutableMapOf<String, PersonalMacSessionCoordinator>()
    private val pairingMutex = Mutex()

    @Synchronized
    fun personal(installationId: String): PersonalMacSessionCoordinator =
        personalSessions.getOrPut(installationId) {
            PersonalMacSessionCoordinator(
                store = store,
                connector = WebSocketRelayConnector(lanDiscovery = NsdLanDiscoveryProvider(app)),
                vault = vault,
                lockDirectory = locks,
                stepUpSigner = signer,
                installationId = installationId,
            )
        }

    fun pairedMac(hostPublicKey: ByteArray): InstallationConnection? {
        val hostKey = Base64.getUrlEncoder().withoutPadding().encodeToString(hostPublicKey)
        return store.listConnections().firstOrNull { it.personalMetadata?.hostPublicKeyBase64Url == hostKey }
    }

    /** What a scanned Mac's code is, asked of the Mac itself. One from before it could say is only not named. */
    suspend fun describePersonalMac(offer: ParsedPairingOffer): PairingCodeAnswer =
        WebSocketRelayConnector(lanDiscovery = NsdLanDiscoveryProvider(app)).describeOffer(offer)
            ?.let(PairingCodeAnswer::of) ?: PairingCodeAnswer.NOT_SAID

    suspend fun pairPersonalMac(uri: String, displayName: String, deviceName: String): Boolean = pairingMutex.withLock {
        val offer = ParsedPairingOffer.parse(uri)
        val previous = pairedMac(offer.hostPublicKey)
        val id = previous?.id ?: "mac-${UUID.randomUUID()}"
        try {
            personal(id).pairAndConnect(uri, displayName, deviceName)
        } catch (_: PersonalInstallationAlreadyExistsException) {
            store.selectActiveInstallation(id)
        } catch (err: CancellationException) {
            throw err
        } catch (err: Exception) {
            // A transient first reconnect failure does not undo a successful pairing.
            val connId = store.findById(id)?.connId
            if (connId == null || connId == previous?.connId) throw err
        } finally {
            if (store.findById(id) == null) forgetPersonal(id)
        }
        store.findById(id)?.personalMetadata?.signedIn == true
    }

    suspend fun maintainPersonalConnections(): Unit = coroutineScope {
        val jobs = mutableMapOf<String, Job>()
        store.projections.map { projections ->
            projections.filter { it.kind == InstallationConnection.Kind.PERSONAL_MAC }
                .map { it.installationId }.toSet()
        }.distinctUntilChanged().collect { ids ->
            for (removed in jobs.keys - ids) jobs.remove(removed)?.cancel()
            for (added in ids - jobs.keys) jobs[added] = launch { personal(added).maintainConnection() }
        }
    }

    @Synchronized
    private fun personalSnapshot() = personalSessions.values.toList()

    @Synchronized
    private fun forgetPersonal(installationId: String) {
        personalSessions.remove(installationId)?.shutdown()
    }

    fun unpairPersonalMac(installationId: String) {
        personal(installationId).unpairLocalMac()
        forgetPersonal(installationId)
    }
    private val connectivityManager =
        app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            personalSnapshot().forEach { it.triggerDirectUpgrade() }
        }
    }

    init {
        runCatching { connectivityManager?.registerDefaultNetworkCallback(networkCallback) }
    }
    val organisation = OrganisationSessionCoordinator(
        store = store,
        vault = vault,
        oauthClient = PkceOAuthClient(
            configuredRedirectUri = BuildConfig.ORGANISATION_OAUTH_REDIRECT,
            unauthenticatedRoundTrip = ::https,
        ),
        tokenManager = OrganisationTokenManager(
            store = store,
            vault = vault,
            lockDirectory = locks,
            refreshRoundTrip = ::https,
        ),
        stepUpSigner = signer,
        waitingDeviceName = defaultDeviceName,
    )

    private suspend fun https(origin: String, request: TransportRequest) =
        OrganisationSessionCoordinator.defaultHttpsRoundTrip(
            origin, request, request.idempotencyKey?.let { request.headers + ("Idempotency-Key" to it) } ?: request.headers,
        )

    suspend fun transport(connection: InstallationConnection, pairedOnly: Boolean = false): ApiTransport? =
        when (connection.kind) {
            InstallationConnection.Kind.ORGANISATION ->
                organisation.transportForOrganisation(connection.id, connection.connId)
            InstallationConnection.Kind.PERSONAL_MAC -> {
                if (store.findById(connection.id)?.connId != connection.connId) null else {
                    val session = personal(connection.id)
                    if (pairedOnly) session.reconnectPairedPushTransport(connection, store)
                    else session.reconnectForDevice(connection.connId)
                }
            }
        }

    class Lease internal constructor(val runtime: SessionRuntime) : Closeable {
        private var released = false

        override fun close() = synchronized(Companion) {
            if (!released) {
                released = true
                if (--owners == 0) {
                    current = null
                    runCatching { runtime.connectivityManager?.unregisterNetworkCallback(runtime.networkCallback) }
                    runtime.personalSnapshot().forEach { it.shutdown() }
                }
            }
        }
    }

    companion object {
        private var current: SessionRuntime? = null
        private var owners = 0

        @Synchronized
        fun acquire(context: Context): Lease {
            val runtime = current ?: SessionRuntime(context.applicationContext).also { current = it }
            owners++
            return Lease(runtime)
        }
    }
}
