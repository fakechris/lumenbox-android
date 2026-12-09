package com.lumenopen.lumenbox.app

import com.lumenopen.lumenbox.contract.WakePayload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FcmWakeTest {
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
