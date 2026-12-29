package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.me.ConnectionStatus
import com.lumenopen.lumenbox.relay.TransportPathMode
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LiveMacStatusTest {
    @Test
    fun `only the matching online session reports a route`() {
        val direct = PersonalMacSessionState.Online("mac", "Desk", "phone", TransportPathMode.DIRECT, "", emptyList(), "")
        assertEquals(ConnectionStatus.Direct, liveMacStatus("mac", direct))
        assertEquals(ConnectionStatus.Relay, liveMacStatus("mac", direct.copy(mode = TransportPathMode.RELAY)))
        assertEquals(ConnectionStatus.Away(null), liveMacStatus("other", direct))
        assertEquals(ConnectionStatus.Away(null), liveMacStatus("mac", null))
        val disconnected = PersonalMacSessionState.Disconnected("mac", "Desk", null, lastSeenAt = null)
        assertEquals(ConnectionStatus.Reconnecting, liveMacStatus("mac", disconnected))
        assertEquals(ConnectionStatus.MacAsleep("then"),
            liveMacStatus("mac", PersonalMacSessionState.HostSleeping("mac", "Desk", "then", "sleep")))
    }
}
