package com.lumenopen.lumenbox.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.lumenopen.lumenbox.app.security.AndroidKeyStoreVault
import com.lumenopen.lumenbox.app.security.AndroidKeystoreStepUpSigner
import com.lumenopen.lumenbox.app.security.DeviceAuthCapabilityProbe
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.relay.WebSocketRelayConnector
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.session.PersonalMacSessionCoordinator
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import java.io.Closeable
import java.io.File

/** Activities and background jobs borrow the same sessions for as long as their lifetimes overlap. */
internal class SessionRuntime private constructor(app: Context) {
    val store = AppInstallationStore.get(app)
    private val vault = AndroidKeyStoreVault(app)
    private val locks = File(app.noBackupFilesDir, "locks")
    val signer = runCatching {
        AndroidKeystoreStepUpSigner(capabilityProbe = { DeviceAuthCapabilityProbe.probe(app) })
    }.getOrNull()
    val personal = PersonalMacSessionCoordinator(
        store = store,
        connector = WebSocketRelayConnector(lanDiscovery = NsdLanDiscoveryProvider(app)),
        vault = vault,
        lockDirectory = locks,
        stepUpSigner = signer,
    )
    private val connectivityManager =
        app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            personal.triggerDirectUpgrade()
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
    )

    private suspend fun https(origin: String, request: TransportRequest) =
        OrganisationSessionCoordinator.defaultHttpsRoundTrip(
            origin, request, request.idempotencyKey?.let { request.headers + ("Idempotency-Key" to it) } ?: request.headers,
        )

    suspend fun transport(connection: InstallationConnection, pairedOnly: Boolean = false): ApiTransport? =
        when (connection.kind) {
            InstallationConnection.Kind.ORGANISATION ->
                organisation.transportForOrganisation(connection.id, connection.connId)
            InstallationConnection.Kind.PERSONAL_MAC ->
                if (pairedOnly) personal.reconnectPairedPushTransport(connection, store)
                else personal.reconnectForDevice(connection.connId)
        }

    class Lease internal constructor(val runtime: SessionRuntime) : Closeable {
        private var released = false

        override fun close() = synchronized(Companion) {
            if (!released) {
                released = true
                if (--owners == 0) {
                    current = null
                    runCatching { runtime.connectivityManager?.unregisterNetworkCallback(runtime.networkCallback) }
                    runtime.personal.shutdown()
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
