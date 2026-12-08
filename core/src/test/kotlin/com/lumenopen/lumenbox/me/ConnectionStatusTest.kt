package com.lumenopen.lumenbox.me

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.relay.TransportPathMode
import com.lumenopen.lumenbox.session.MacSessionProblem
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import com.lumenopen.lumenbox.storage.InstallationPresence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.IOException
import javax.net.ssl.SSLHandshakeException

/**
 * What is the case with a connection (`INV-2763`): one code per state a personal Mac's session or
 * an installation's presence can be in, and each code is one the app has a sentence for.
 */
class ConnectionStatusTest {
    private val seen = "2026-12-07T09:58:00Z"

    private fun online(mode: TransportPathMode) = PersonalMacSessionState.Online(
        installationId = "p",
        displayName = "Studio Mac",
        deviceId = "dev_1",
        mode = mode,
        selectedUrl = "https://studio.example",
        scopes = emptyList(),
        connectedAt = "2026-12-07T10:00:00Z",
    )

    private fun disconnected(problem: MacSessionProblem?) = PersonalMacSessionState.Disconnected(
        installationId = "p",
        displayName = "Studio Mac",
        errorCode = "relay_closed",
        problem = problem,
        detail = null,
        lastSeenAt = seen,
    )

    @Test
    fun `a personal Mac, by where its session stands`() {
        assertEquals(ConnectionStatus.NotSetUp, ConnectionStatuses.of(PersonalMacSessionState.Unpaired))
        assertEquals(ConnectionStatus.Pairing, ConnectionStatuses.of(PersonalMacSessionState.Pairing("Studio Mac")))
        assertEquals(ConnectionStatus.Reconnecting, ConnectionStatuses.of(PersonalMacSessionState.Connecting("p", "Studio Mac", seen)))
        assertEquals(ConnectionStatus.Direct, ConnectionStatuses.of(online(TransportPathMode.DIRECT)))
        assertEquals(ConnectionStatus.Relay, ConnectionStatuses.of(online(TransportPathMode.RELAY)))
        assertEquals(ConnectionStatus.MacAsleep(seen), ConnectionStatuses.of(PersonalMacSessionState.HostSleeping("p", "Studio Mac", seen, "suspend")))
        assertEquals(ConnectionStatus.Reconnecting, ConnectionStatuses.of(disconnected(MacSessionProblem.MAC_DISCONNECTED)))
        assertEquals(ConnectionStatus.Reconnecting, ConnectionStatuses.of(disconnected(null)))
        assertEquals(ConnectionStatus.NotSetUp, ConnectionStatuses.of(disconnected(MacSessionProblem.PAIRING_CREDENTIAL_LOST)))
    }

    @Test
    fun `an installation known by its presence, and by how its last request ended`() {
        assertEquals(ConnectionStatus.Direct, ConnectionStatuses.of(InstallationPresence.OnlineDirect))
        assertEquals(ConnectionStatus.Relay, ConnectionStatuses.of(InstallationPresence.OnlineRelay))
        assertEquals(ConnectionStatus.MacAsleep(seen), ConnectionStatuses.of(InstallationPresence.HostSleeping(seen)))
        assertEquals(ConnectionStatus.Away(seen), ConnectionStatuses.of(InstallationPresence.Disconnected(seen)))
        assertEquals(ConnectionStatus.Away(null), ConnectionStatuses.of(InstallationPresence.Disconnected()))

        val away = InstallationPresence.Disconnected(seen)
        assertEquals(ConnectionStatus.SignInExpired, ConnectionStatuses.of(away, ConnectionFailure.SIGN_IN_EXPIRED))
        assertEquals(ConnectionStatus.ServerUnreachable, ConnectionStatuses.of(away, ConnectionFailure.SERVER_UNREACHABLE))
        assertEquals(ConnectionStatus.UntrustedCertificate, ConnectionStatuses.of(away, ConnectionFailure.UNTRUSTED_CERTIFICATE))
        // A Mac that is asleep is said to be asleep, whatever an earlier request did.
        assertEquals(
            ConnectionStatus.MacAsleep(seen),
            ConnectionStatuses.of(InstallationPresence.HostSleeping(seen), ConnectionFailure.SIGN_IN_EXPIRED),
        )
        // A stale online presence does not hide how the last request failed.
        assertEquals(ConnectionStatus.SignInExpired, ConnectionStatuses.of(InstallationPresence.OnlineDirect, ConnectionFailure.SIGN_IN_EXPIRED))
        assertEquals(ConnectionStatus.ServerUnreachable, ConnectionStatuses.of(InstallationPresence.OnlineRelay, ConnectionFailure.SERVER_UNREACHABLE))
        assertEquals(
            ConnectionStatus.UntrustedCertificate,
            ConnectionStatuses.of(InstallationPresence.OnlineDirect, ConnectionFailure.UNTRUSTED_CERTIFICATE),
        )
    }

    @Test
    fun `how a request's ending is read`() {
        assertEquals(ConnectionFailure.SIGN_IN_EXPIRED, ConnectionStatuses.failureOf(OrganisationAuthException(AuthProblem.REFRESH_DENIED_HTTP, httpStatus = 401)))
        assertEquals(ConnectionFailure.SIGN_IN_EXPIRED, ConnectionStatuses.failureOf(OrganisationAuthException(AuthProblem.REFRESH_FAILED_HTTP, httpStatus = 401)))
        assertEquals(ConnectionFailure.SIGN_IN_EXPIRED, ConnectionStatuses.failureOf(OrganisationAuthException(AuthProblem.REFRESH_FAILED_HTTP, httpStatus = 403)))
        assertEquals(ConnectionFailure.SERVER_UNREACHABLE, ConnectionStatuses.failureOf(OrganisationAuthException(AuthProblem.REFRESH_FAILED_HTTP, httpStatus = 503)))
        assertEquals(ConnectionFailure.SERVER_UNREACHABLE, ConnectionStatuses.failureOf(OrganisationAuthException(AuthProblem.REFRESH_FAILED_HTTP)))
        assertEquals(ConnectionFailure.SIGN_IN_EXPIRED, ConnectionStatuses.failureOf(OrganisationAuthException(AuthProblem.MISSING_REFRESH_TOKEN)))
        assertEquals(ConnectionFailure.SIGN_IN_EXPIRED, ConnectionStatuses.failureOf(OrganisationAuthException(AuthProblem.CONNECTION_MISSING)))
        // A wrong address is its own problem, not the connection's.
        assertNull(ConnectionStatuses.failureOf(OrganisationAuthException(AuthProblem.NOT_ORGANISATION_SERVER)))
        assertEquals(ConnectionFailure.SERVER_UNREACHABLE, ConnectionStatuses.failureOf(IOException("Connection refused")))
        assertEquals(ConnectionFailure.UNTRUSTED_CERTIFICATE, ConnectionStatuses.failureOf(SSLHandshakeException("Chain not trusted")))
        assertEquals(ConnectionFailure.SIGN_IN_EXPIRED, ConnectionStatuses.failureOf(ApiEnvelopeException(401, ApiErrorEnvelope("unauthenticated", "expired"))))
        assertEquals(ConnectionFailure.SERVER_UNREACHABLE, ConnectionStatuses.failureOf(ApiEnvelopeException(503, ApiErrorEnvelope("internal", "later"))))
        assertEquals(ConnectionFailure.SERVER_UNREACHABLE, ConnectionStatuses.failureOf(ApiEnvelopeException(408, ApiErrorEnvelope("timeout", "later"))))
        // A refusal of one request is not the connection's doing.
        assertNull(ConnectionStatuses.failureOf(ApiEnvelopeException(409, ApiErrorEnvelope("decision-refused", "no"))))
        assertNull(ConnectionStatuses.failureOf(IllegalStateException("x")))
    }

    @Test
    fun `every state has a name the bundle may write, and no other`() {
        assertEquals(
            setOf(
                "direct", "relay", "reconnecting", "mac_asleep", "away", "pairing",
                "sign_in_expired", "server_unreachable", "untrusted_certificate", "not_set_up",
            ),
            DiagnosticsBundle.connectionNames,
        )
    }
}
