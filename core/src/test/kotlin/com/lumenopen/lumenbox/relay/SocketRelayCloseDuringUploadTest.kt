package com.lumenopen.lumenbox.relay

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64

/**
 * The peer closes while an upload is still going out, and another frame is queued after that.
 *
 * `RelaySocketOnDeviceTest` does the same on an emulator, but cannot choose when its Close
 * arrives: under load the upload may have left before the Close is handled. Here the peer holds
 * the upload unread until the Close has been handled, so the order is fixed.
 */
class SocketRelayCloseDuringUploadTest {
    @Test
    fun `a frame queued after the peer's Close was handled is not written and the Close reply is followed by a closed socket`() =
        runBlocking {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 10_000
                val closeBody = byteArrayOf(3, 0xe8.toByte()) + "peer closed".toByteArray()
                val uploadSize = 8 * 1024 * 1024
                val laterFrameQueued = CompletableDeferred<Unit>()
                val peerReply = async(Dispatchers.IO) {
                    server.accept().use { peer ->
                        val input = upgrade(peer)
                        // The header only. The upload itself waits in the socket, half written.
                        assertEquals(0x82, input.readUnsignedByte())
                        assertEquals(0xff, input.readUnsignedByte())
                        assertEquals(uploadSize.toLong(), input.readLong())
                        peer.getOutputStream().apply {
                            write(byteArrayOf(0x88.toByte(), closeBody.size.toByte()) + closeBody)
                            flush()
                        }
                        withTimeout(5_000) { laterFrameQueued.await() }
                        val buffer = ByteArray(64 * 1024)
                        input.readFully(ByteArray(4))
                        repeat(uploadSize / buffer.size) { input.readFully(buffer) }
                        readFrame(input) to input.read()
                    }
                }

                val closed = CompletableDeferred<Pair<Int, String>>()
                val uploading = SocketRelayWebSocketFactory().connect("ws://127.0.0.1:${server.localPort}/ws", 5_000)
                uploading.onClose { code, reason -> closed.complete(code to reason) }
                uploading.sendBinary(ByteArray(uploadSize))

                // The Close has been handled, and the upload is still going out: the peer has read none of it.
                assertEquals(1000 to "peer closed", withTimeout(5_000) { closed.await() })
                uploading.sendText("queued behind upload")
                laterFrameQueued.complete(Unit)

                val (reply, afterReply) = withTimeout(10_000) { peerReply.await() }
                assertEquals(0x88 to closeBody.toList(), reply)
                assertEquals(-1, afterReply)
            }
        }

    @Test
    fun `an idle socket survives pong and disconnects if the next probe goes unanswered`() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5_000
            val peer = async(Dispatchers.IO) {
                server.accept().use { socket ->
                    val input = upgrade(socket)
                    assertEquals(0x89, readFrame(input).first)
                    socket.getOutputStream().apply {
                        write(byteArrayOf(0x8a.toByte(), 0))
                        flush()
                    }
                    assertEquals(0x89, readFrame(input).first)
                    assertEquals(-1, input.read())
                }
            }
            val closed = CompletableDeferred<Int>()
            val socket = SocketRelayWebSocketFactory(heartbeatMillis = 400)
                .connect("ws://127.0.0.1:${server.localPort}/ws", 5_000)
            socket.onClose { code, _ -> closed.complete(code) }
            assertEquals(1006, withTimeout(8_000) { closed.await() })
            peer.await()
        }
    }

    private fun upgrade(peer: Socket): DataInputStream {
        peer.soTimeout = 10_000
        val input = DataInputStream(peer.getInputStream())
        val key = generateSequence { readHeaderLine(input).takeIf(String::isNotEmpty) }
            .toList()
            .first { it.startsWith("Sec-WebSocket-Key:") }.substringAfter(':').trim()
        val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
            .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII)))
        peer.getOutputStream().apply {
            write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n" +
                "Connection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n").toByteArray(Charsets.US_ASCII))
            flush()
        }
        return input
    }

    private fun readHeaderLine(input: DataInputStream): String = buildString {
        while (true) {
            val byte = input.readUnsignedByte()
            if (byte == '\n'.code) break
            if (byte != '\r'.code) append(byte.toChar())
        }
    }

    private fun readFrame(input: DataInputStream): Pair<Int, List<Byte>> {
        val opcode = input.readUnsignedByte()
        val size = input.readUnsignedByte()
        assertTrue(size and 0x80 != 0)
        val mask = ByteArray(4).also(input::readFully)
        val wire = ByteArray(size and 0x7f).also(input::readFully)
        return opcode to wire.mapIndexed { i, byte -> (byte.toInt() xor mask[i % mask.size].toInt()).toByte() }
    }
}
