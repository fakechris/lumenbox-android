package com.lumenopen.lumenbox.app

import com.lumenopen.lumenbox.contract.WakePayload
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.PersonalMacPairingMetadata
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FcmWakeTest {
    @Test
    fun `relay's own deadline returns unavailable but a caller deadline still cancels`() = runBlocking {
        assertNull(withPairedPushReconnectDeadline { withTimeout(10L) { awaitCancellation() } })
        val continued = withTimeoutOrNull(10L) {
            withPairedPushReconnectDeadline<String> { awaitCancellation() }
            true
        }
        assertNull(continued)
    }

    @Test
    fun `organisation and signed-in personal pairings are eligible but legacy personal is not`() {
        val personal = InstallationConnection(
            id = "personal",
            connId = "conn_fixture",
            kind = InstallationConnection.Kind.PERSONAL_MAC,
            displayName = "Fixture",
            serverOriginOrRelayUrl = "wss://relay.invalid",
            personalMetadata = PersonalMacPairingMetadata(
                hostPublicKeyBase64Url = "fixture",
                routeId = "fixture",
                directUrls = emptyList(),
                deviceId = "device_fixture",
                scopes = emptyList(),
                signedIn = false,
            ),
        )
        assertFalse(personal.supportsFcmWake())
        assertFalse(personal.copy(personalMetadata = null).supportsFcmWake())
        assertTrue(personal.copy(personalMetadata = personal.personalMetadata!!.copy(signedIn = true)).supportsFcmWake())
        assertTrue(personal.copy(kind = InstallationConnection.Kind.ORGANISATION, personalMetadata = null).supportsFcmWake())
    }

    @Test
    fun `only the gateway's opaque wake envelope can schedule a notification`() {
        val envelope = mapOf("kind" to "wake", "connId" to "c_org_test", "seq" to "123")
        assertEquals(WakePayload("c_org_test", 123), parseFcmWake(envelope))
        assertNull(parseFcmWake(envelope - "connId"))
        assertNull(parseFcmWake(envelope + ("kind" to "approval")))
        assertNull(parseFcmWake(envelope + ("seq" to "-1")))
        assertNull(parseFcmWake(envelope + ("seq" to "999999999999999999999999")))
        assertNull(parseFcmWake(envelope + ("connId" to "../another-server")))
        assertNull(parseFcmWake(envelope + ("inboxId" to "untrusted-id")))
    }
}
