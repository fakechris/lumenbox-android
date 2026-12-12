package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.conversation.LiveSseConnector
import com.lumenopen.lumenbox.relay.HostMuxHandlers
import com.lumenopen.lumenbox.relay.NoiseRelayException
import com.lumenopen.lumenbox.relay.VirtualHttpRequest
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import com.lumenopen.lumenbox.relay.NoiseCipherState
import com.lumenopen.lumenbox.relay.NoiseTransportSession
import com.lumenopen.lumenbox.relay.RelayMux
import com.lumenopen.lumenbox.relay.StreamTarget
import com.lumenopen.lumenbox.relay.VirtualStreamRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * A stream over the relay gives its window credit back as the collector consumes it (INV-2392): a
 * collector that stops stops the Mac too, within the window (and what one event adds while it is
 * being parsed); and the credit is returned along the answer's head and a refusal's body, which can
 * be longer than the window, so neither stalls.
 */
class RelayStreamWindowTest {
    private val keyClientToHost = ByteArray(32) { (it + 1).toByte() }
    private val keyHostToClient = ByteArray(32) { (it + 65).toByte() }

    /** The window each side grants: small, so a few events fill it. */
    private val window = 4096

    /** One phone's mux and one host's mux over a pair of transport ciphers, wired in memory. */
    private class Pair(val client: RelayMux, val host: RelayMux)

    private fun silentClient() = RelayMux(
        role = RelayMux.Role.CLIENT,
        session = NoiseTransportSession(send = NoiseCipherState(keyClientToHost), receive = NoiseCipherState(keyHostToClient)),
        sendWire = {},
        initialWindowBytes = 4,
        stallMillis = 500,
    )

    @Test
    fun `silent responses stream opens and blocked uploads close the connection and wake its owner`() = runTest {
        val waits = listOf<suspend (RelayMux) -> Unit>(
            { it.request(VirtualHttpRequest("GET", "/api/v1/me")) },
            { it.openStream(VirtualStreamRequest(StreamTarget.EVENTS, "/api/v1/events")) },
            { it.request(VirtualHttpRequest("POST", "/upload", body = ByteArray(8))) },
        )
        for (wait in waits) {
            val client = silentClient()
            var closures = 0
            client.onClosed { closures++ }
            val failure = runCatching { wait(client) }.exceptionOrNull()
            assertEquals("relay_timeout", (failure as? NoiseRelayException)?.code)
            assertTrue(client.isClosed)
            assertEquals(1, closures)
        }
    }

    @Test
    fun `a caller giving up earlier leaves the shared mux open`() = runTest {
        val client = silentClient()
        try {
            assertEquals(null, withTimeoutOrNull(10) { client.request(VirtualHttpRequest("GET", "/api/v1/me")) })
            assertTrue(!client.isClosed)
        } finally {
            client.close()
        }
    }

    private fun pair(window: Int, hostHandlers: HostMuxHandlers): Pair {
        lateinit var clientMux: RelayMux
        lateinit var hostMux: RelayMux
        val client = RelayMux(
            role = RelayMux.Role.CLIENT,
            session = NoiseTransportSession(send = NoiseCipherState(keyClientToHost), receive = NoiseCipherState(keyHostToClient)),
            sendWire = { wire -> hostMux.receiveWire(wire) },
            initialWindowBytes = window,
        )
        val host = RelayMux(
            role = RelayMux.Role.HOST,
            session = NoiseTransportSession(send = NoiseCipherState(keyHostToClient), receive = NoiseCipherState(keyClientToHost)),
            sendWire = { wire -> clientMux.receiveWire(wire) },
            handlers = hostHandlers,
            deviceId = "dev_1",
            initialWindowBytes = window,
        )
        clientMux = client
        hostMux = host
        return Pair(client, host)
    }

    /** A stream left as it is after the test: nothing waits on it. */
    private fun Pair.close() = runBlocking {
        client.close()
        host.close()
    }

    @Test
    fun `a collector that stops stops the Mac too, within the window`() = runBlocking {
        val frameBytes = 3000
        val frames = 20
        val frame = ("data: " + "x".repeat(frameBytes - 7) + "\n\n").toByteArray(Charsets.UTF_8)
        /** How many of the host's sends completed. */
        val completed = AtomicInteger()
        val hostHandlers = object : HostMuxHandlers {
            override suspend fun onOpenStream(req: VirtualStreamRequest, stream: com.lumenopen.lumenbox.relay.DuplexRelayStream, deviceId: String?) {
                repeat(frames) { _ ->
                    stream.send(frame, binary = false)
                    completed.incrementAndGet()
                }
                stream.close()
            }
        }
        val pair = pair(window, hostHandlers)
        try {
            val connector = LiveSseConnector.overRelayMux { pair.client }
            val taken = AtomicInteger()
            val firstTaken = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val collecting = launch(Dispatchers.Default) {
                connector.openSseStream(StreamTarget.CONVERSATION_STREAM, "/api/v1/conversations/c1/stream", null).collect { _ ->
                    if (taken.incrementAndGet() == 1) {
                        firstTaken.complete(Unit)
                        // The collector stops here, as one would that writes to a slow screen.
                        resume.await()
                    }
                }
            }
            firstTaken.await()
            // Time for the host to run ahead, if it could.
            kotlinx.coroutines.delay(300)

            // Frame 1 is in the collector, its credit still out; frame 2 is parsed and waiting to be
            // emitted, its bytes credited as they were parsed. Frame 3 has no credit to travel on.
            assertEquals(2, completed.get(), "the host sent past the window while the collector was stopped")
            assertEquals(1, taken.get())

            resume.complete(Unit)
            collecting.join()
            assertEquals(frames, taken.get(), "every event arrived once the collector went on")
            assertEquals(frames, completed.get())
        } finally {
            pair.close()
        }
    }

    @Test
    fun `the credit goes back along an answer's head longer than the window`() = runBlocking {
        // 10 KiB of headers with a 4 KiB window: the head is read through, piece by piece.
        val headers = (1..200).joinToString("\r\n") { "x-header-$it: " + "h".repeat(45) }
        val head = "HTTP/1.1 200 OK\r\ncontent-type: text/event-stream\r\n$headers\r\n\r\n"
        val body = "data: hello\n\n".toByteArray(Charsets.UTF_8)
        val hostHandlers = object : HostMuxHandlers {
            override suspend fun onOpenStream(req: VirtualStreamRequest, stream: com.lumenopen.lumenbox.relay.DuplexRelayStream, deviceId: String?) {
                stream.send(head.toByteArray(Charsets.UTF_8), binary = true)
                stream.send(body, binary = true)
                stream.close()
            }
        }
        val pair = pair(window, hostHandlers)
        try {
            val connector = LiveSseConnector.overRelayMux { pair.client }
            val frames = connector.openSseStream(StreamTarget.EVENTS, "/api/v1/events", null).toList()
            assertEquals(listOf("hello"), frames.map { it.data })
        } finally {
            pair.close()
        }
    }

    @Test
    fun `a character a record cuts in two is one character`() = runBlocking {
        // Every multi-byte character of the event is sent as two or three records, cut one and two
        // bytes in, as a sender slicing at its credit would.
        val text = "data: é 你好 🛰\n\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val cuts = mutableListOf(0)
        var at = 0
        while (at < bytes.size) {
            val length = when (bytes[at].toInt() and 0xFF) {
                in 0x00..0x7F -> 1
                in 0xC0..0xDF -> 2
                in 0xE0..0xEF -> 3
                else -> 4
            }
            if (length > 1) {
                cuts += at + 1
                if (length > 2) cuts += at + 2
            }
            cuts += at + length
            at += length
        }
        val pieces = cuts.zipWithNext { from, to -> bytes.copyOfRange(from, to) }
        assertTrue(pieces.size > 10, "cut into ${pieces.size} records")
        val hostHandlers = object : HostMuxHandlers {
            override suspend fun onOpenStream(req: VirtualStreamRequest, stream: com.lumenopen.lumenbox.relay.DuplexRelayStream, deviceId: String?) {
                pieces.forEach { stream.send(it, binary = false) }
                stream.close()
            }
        }
        val pair = pair(window, hostHandlers)
        try {
            val connector = LiveSseConnector.overRelayMux { pair.client }
            val frames = connector.openSseStream(StreamTarget.EVENTS, "/api/v1/events", null).toList()
            assertEquals(listOf("é 你好 🛰"), frames.map { it.data })
        } finally {
            pair.close()
        }
    }

    @Test
    fun `the credit goes back along a refusal body longer than the window, so the refusal is read whole`() {
        runBlocking {
        // 70 KiB of refusal body with a 4 KiB window: read past the window up to the connector's
        // own bound, which is what it reports — not a stall.
        val refusal = "HTTP/1.1 401 X\r\ncontent-type: application/json\r\n\r\n" + "x".repeat(70 * 1024)
        val hostHandlers = object : HostMuxHandlers {
            override suspend fun onOpenStream(req: VirtualStreamRequest, stream: com.lumenopen.lumenbox.relay.DuplexRelayStream, deviceId: String?) {
                stream.send(refusal.toByteArray(Charsets.UTF_8), binary = true)
                stream.close()
            }
        }
        val pair = pair(window, hostHandlers)
        try {
            val connector = LiveSseConnector.overRelayMux { pair.client }
            try {
                connector.openSseStream(StreamTarget.EVENTS, "/api/v1/events", null).toList()
                fail<Nothing>("the refusal should have been given up")
            } catch (err: IllegalStateException) {
                assertTrue(err.message!!.contains("refusal body exceeds"), err.message)
            }
        } finally {
            pair.close()
        }
        }
    }
}
