package com.lumenopen.lumenbox.desktop

import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * Watching a desktop that failed to start can be started again (`INV-2585`): a failure leaves the
 * session in one named state, and the next start goes the whole way again — a new ticket, and a
 * new attempt at the stream.
 */
class DesktopWatchRetryTest {
    @Test
    fun `a watch that failed to connect can be started again`() = runTest {
        val store = InstallationStore(InMemoryKeyStoreVault(), File(Files.createTempDirectory("lumenbox-desktop-retry").toFile(), "store"))
        store.addConnection(
            InstallationConnection(
                id = "org-retry",
                connId = "c_retry",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Retry Corp",
                serverOriginOrRelayUrl = "https://retry.lumenbox.example",
            ),
        )
        // Each ticket request is answered with a view ticket of its own.
        var ticketsAsked = 0
        val transport = ApiTransport {
            ticketsAsked += 1
            val ticket = "tk_view_$ticketsAsked"
            TransportResponse(
                200,
                mapOf("content-type" to "application/json"),
                viewTicket(ticket).toByteArray(StandardCharsets.UTF_8),
            )
        }
        var streamsOpened = 0
        val ticketsOpenedWith = mutableListOf<String>()
        val coordinator = ReadOnlyDesktopSessionCoordinator(
            connectionId = "org-retry",
            store = store,
            transportProvider = { transport },
            streamOpenerProvider = {
                DesktopBinaryStreamOpener { issued ->
                    streamsOpened += 1
                    ticketsOpenedWith += issued.ticket
                    // What a connection that times out says: kept apart for the log, never for the screen.
                    throw IOException("connect timed out after 8000 ms")
                }
            },
        )

        suspend fun failedStart(): DesktopViewerSessionState.Disconnected {
            val failure = runCatching { coordinator.startWatching("agent-ops") }.exceptionOrNull()
            assertTrue(failure is IOException, "the failure still comes back from the start")
            return coordinator.state.value as DesktopViewerSessionState.Disconnected
        }

        val first = failedStart()
        assertEquals(DesktopWatchProblem.STREAM_CONNECT_FAILED, first.reason, "the session says how it ended")
        assertEquals("connect timed out after 8000 ms", first.detail, "and keeps the raw cause apart, for logs")

        // Again: a new attempt at the stream is made — the failure did not leave the session stuck.
        val second = failedStart()
        assertEquals(DesktopWatchProblem.STREAM_CONNECT_FAILED, second.reason)
        assertEquals(2, streamsOpened, "the second start gets as far as opening the stream again")
        assertEquals(2, ticketsAsked, "and asks for its ticket again: a view ticket is for one use, and lives a minute")
        assertEquals(listOf("tk_view_1", "tk_view_2"), ticketsOpenedWith, "opening the stream with the ticket asked for then, not the one from before")
    }

    private companion object {
        fun viewTicket(ticket: String) =
            """{"ticket":"$ticket","path":"/desktop/1/websockify?ticket=$ticket","relayPath":"/vnc-ro/1/websockify?ticket=$ticket","mode":"view","expiresInSeconds":60,"expiresAt":"2026-11-28T10:01:00Z"}"""
    }
}
