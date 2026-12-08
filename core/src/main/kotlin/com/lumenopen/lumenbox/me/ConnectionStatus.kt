package com.lumenopen.lumenbox.me

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.relay.TransportPathMode
import com.lumenopen.lumenbox.session.MacSessionProblem
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import com.lumenopen.lumenbox.storage.InstallationPresence
import java.io.IOException
import javax.net.ssl.SSLException

/**
 * What is the case with an installation's connection right now (`INV-2763`): one code per state,
 * and the app gives each code one sentence a person can act on. There is no "connection failed":
 * every state says what is the case, and what to do about it. A personal Mac is named by its own
 * name — the phone is another device — which the sentence is given from the installation.
 */
sealed interface ConnectionStatus {
    /** Reached over the local network or a tailnet. */
    data object Direct : ConnectionStatus

    /** Reached through the relay. */
    data object Relay : ConnectionStatus

    /** Not reached now, and the phone is trying again by itself. */
    data object Reconnecting : ConnectionStatus

    /** The Mac is asleep; last seen at [lastSeenAt] when that is known. */
    data class MacAsleep(val lastSeenAt: String?) : ConnectionStatus

    /** Not reached, and nothing is trying by itself; last seen at [lastSeenAt] when that is known. */
    data class Away(val lastSeenAt: String?) : ConnectionStatus

    /** Pairing is under way. */
    data object Pairing : ConnectionStatus

    /** The sign-in ran out: signing in again is what makes it work. */
    data object SignInExpired : ConnectionStatus

    /** The server was not reached: the network is what to check. */
    data object ServerUnreachable : ConnectionStatus

    /** The server's certificate was not accepted. */
    data object UntrustedCertificate : ConnectionStatus

    /** Not paired or not signed in on this phone yet. */
    data object NotSetUp : ConnectionStatus
}

/** How a request to an installation ended when it did not succeed — the kinds a sentence depends on. */
enum class ConnectionFailure { SIGN_IN_EXPIRED, SERVER_UNREACHABLE, UNTRUSTED_CERTIFICATE }

object ConnectionStatuses {
    /** A personal Mac, by where its session stands. */
    fun of(state: PersonalMacSessionState): ConnectionStatus = when (state) {
        is PersonalMacSessionState.Unpaired -> ConnectionStatus.NotSetUp
        is PersonalMacSessionState.Pairing -> ConnectionStatus.Pairing
        is PersonalMacSessionState.Connecting -> ConnectionStatus.Reconnecting
        is PersonalMacSessionState.Online ->
            if (state.mode == TransportPathMode.DIRECT) ConnectionStatus.Direct else ConnectionStatus.Relay
        is PersonalMacSessionState.HostSleeping -> ConnectionStatus.MacAsleep(state.lastSeenAt)
        is PersonalMacSessionState.Disconnected -> when (state.problem) {
            // The pairing is gone from this phone: nothing to reconnect to until it is paired again.
            MacSessionProblem.PAIRING_CREDENTIAL_LOST -> ConnectionStatus.NotSetUp
            // The phone keeps trying by itself, a little further apart each time.
            MacSessionProblem.MAC_DISCONNECTED, null -> ConnectionStatus.Reconnecting
        }
    }

    /**
     * An installation known by its presence, by that presence and by how its last request ended
     * ([lastFailure]; `null` when none ended badly that this phone remembers).
     */
    fun of(presence: InstallationPresence, lastFailure: ConnectionFailure? = null): ConnectionStatus =
        // A Mac that is asleep is said to be asleep, whatever an earlier request did.
        if (presence is InstallationPresence.HostSleeping) {
            ConnectionStatus.MacAsleep(presence.lastSeenAt)
        } else if (lastFailure != null) {
            // How the last request ended stands over a presence stored before it: an installation
            // whose sign-in ran out, or that did not answer, is not connected — whatever was kept.
            when (lastFailure) {
                ConnectionFailure.SIGN_IN_EXPIRED -> ConnectionStatus.SignInExpired
                ConnectionFailure.SERVER_UNREACHABLE -> ConnectionStatus.ServerUnreachable
                ConnectionFailure.UNTRUSTED_CERTIFICATE -> ConnectionStatus.UntrustedCertificate
            }
        } else {
            when (presence) {
                InstallationPresence.OnlineDirect -> ConnectionStatus.Direct
                InstallationPresence.OnlineRelay -> ConnectionStatus.Relay
                is InstallationPresence.Disconnected -> ConnectionStatus.Away(presence.lastSeenAt)
                is InstallationPresence.HostSleeping -> ConnectionStatus.MacAsleep(presence.lastSeenAt)
            }
        }

    /**
     * What a request's ending means for the connection, when it means something a sentence depends
     * on; `null` when it is nothing of those three — the request failing for a reason of its own
     * does not make the connection any of them.
     */
    fun failureOf(error: Throwable): ConnectionFailure? = when (error) {
        is OrganisationAuthException -> when (error.problem) {
            AuthProblem.CONNECTION_MISSING,
            AuthProblem.MISSING_REFRESH_TOKEN,
            AuthProblem.REFRESH_DENIED_HTTP,
            AuthProblem.REFRESH_RESPONSE_MISSING_ACCESS_TOKEN,
            AuthProblem.REFRESH_RESPONSE_MISSING_REFRESH_TOKEN,
            AuthProblem.PKCE_EXPIRED,
            AuthProblem.NO_PENDING_SIGN_IN,
            -> ConnectionFailure.SIGN_IN_EXPIRED

            // The refresh got no envelope to read. Denied by its status, the sign-in ran out; any
            // other status — a 503, a gateway's answer — is the server not answering, credential kept.
            AuthProblem.REFRESH_FAILED_HTTP ->
                if (error.httpStatus == 401 || error.httpStatus == 403) ConnectionFailure.SIGN_IN_EXPIRED else ConnectionFailure.SERVER_UNREACHABLE

            else -> null
        }

        is SSLException -> ConnectionFailure.UNTRUSTED_CERTIFICATE
        is IOException -> ConnectionFailure.SERVER_UNREACHABLE
        is ApiEnvelopeException ->
            when {
                // An authentication refusal that arrived in an error envelope means sign-in ran out too.
                error.statusCode == 401 -> ConnectionFailure.SIGN_IN_EXPIRED
                error.statusCode == 408 || error.statusCode in 500..599 -> ConnectionFailure.SERVER_UNREACHABLE
                else -> null
            }

        else -> null
    }
}
