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
        // Every ticket request is answered with a view ticket.
        val transport = ApiTransport {
            TransportResponse(
                200,
                mapOf("content-type" to "application/json"),
                TICKET.toByteArray(StandardCharsets.UTF_8),
            )
        }
        var streamsOpened = 0
        val coordinator = ReadOnlyDesktopSessionCoordinator(
            connectionId = "org-retry",
            store = store,
            transportProvider = { transport },
            streamOpenerProvider = {
                DesktopBinaryStreamOpener {
                    streamsOpened += 1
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
    }

    private companion object {
        val TICKET = """{"ticket":"tk_view","path":"/desktop/1/websockify?ticket=tk_view","relayPath":"/vnc-ro/1/websockify?ticket=tk_view","mode":"view","expiresInSeconds":60,"expiresAt":"2026-11-28T10:01:00Z"}"""
    }
}
