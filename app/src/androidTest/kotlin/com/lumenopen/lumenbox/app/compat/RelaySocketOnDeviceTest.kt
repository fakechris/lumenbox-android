package com.lumenopen.lumenbox.app.compat

import android.os.StrictMode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.relay.SocketRelayWebSocketFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class RelaySocketOnDeviceTest {
    @Test
    fun mainThreadCanSendHandshakeBinaryAndCloseWithoutWritingToSocket() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5_000
            val pongReceived = CompletableDeferred<Unit>()
            val received = async(Dispatchers.IO) {
                server.accept().use { peer ->
                    val input = upgrade(peer)
                    peer.getOutputStream().apply {
                        write(byteArrayOf(0x89.toByte(), 1, 42))
                        flush()
                    }
                    assertEquals(0x8A to listOf<Byte>(42), readFrame(input))
                    pongReceived.complete(Unit)
                    List(3) { readFrame(input) }
                }
            }

            val client = SocketRelayWebSocketFactory().connect("ws://127.0.0.1:${server.localPort}/ws", 5_000)
            withTimeout(5_000) { pongReceived.await() }
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val previous = StrictMode.getThreadPolicy()
                StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectNetwork().penaltyDeathOnNetwork().build())
                try {
                    client.sendText("client_connect")
                    client.sendBinary(byteArrayOf(1, 2, 3))
                    client.close(1000, "done")
                } finally {
                    StrictMode.setThreadPolicy(previous)
                }
            }

            assertEquals(listOf(
                0x81 to "client_connect".toByteArray().toList(),
                0x82 to listOf<Byte>(1, 2, 3),
                0x88 to (byteArrayOf(3, 0xe8.toByte()) + "done".toByteArray()).toList(),
            ), received.await())

            val closed = CompletableDeferred<Pair<Int, String>>()
            val uploadQueued = CompletableDeferred<Unit>()
            val closeBody = byteArrayOf(3, 0xe8.toByte()) + "peer closed".toByteArray()
            val uploadSize = 8 * 1024 * 1024
            val peerReply = async(Dispatchers.IO) {
                server.accept().use { peer ->
                    val input = upgrade(peer)
                    assertEquals(0x82, input.readUnsignedByte())
                    assertEquals(0xff, input.readUnsignedByte())
                    assertEquals(uploadSize.toLong(), input.readLong())
                    withTimeout(5_000) { uploadQueued.await() }
                    peer.getOutputStream().apply {
                        write(byteArrayOf(0x88.toByte(), closeBody.size.toByte()) + closeBody)
                        flush()
                    }
                    assertEquals(1000 to "peer closed", withTimeout(5_000) { closed.await() })
                    val buffer = ByteArray(8192)
                    input.readFully(ByteArray(4)) // Client frame mask
                    repeat(uploadSize / buffer.size) { input.readFully(buffer) }
                    readUpToCloseReply(input)
                }
            }
            val uploading = SocketRelayWebSocketFactory().connect("ws://127.0.0.1:${server.localPort}/ws", 5_000)
            uploading.onClose { code, reason -> closed.complete(code to reason) }
            uploading.sendBinary(ByteArray(uploadSize))
            uploading.sendText("queued behind upload")
            uploadQueued.complete(Unit)

            // Both orders are legal and this test does not get to choose one. The text frame queued
            // behind the upload is written only if the upload had already left when the Close was
            // handled (on a busy emulator it often has); handled sooner, the text frame is dropped.
            // Either way nothing else comes before the Close reply, and the client closes the
            // connection right after it.
            val outcome = peerReply.await()
            assertEquals(0x88 to closeBody.toList(), outcome.reply)
            assertEquals(-1, outcome.afterReply)
            assertTrue(outcome.beforeReply.isEmpty() ||
                outcome.beforeReply == listOf(0x81 to "queued behind upload".toByteArray().toList()))
        }
    }

    private data class CloseReply(
        val beforeReply: List<Pair<Int, List<Byte>>>,
        val reply: Pair<Int, List<Byte>>,
        val afterReply: Int,
    )

    private fun readUpToCloseReply(input: DataInputStream): CloseReply {
        val beforeReply = mutableListOf<Pair<Int, List<Byte>>>()
        while (true) {
            val frame = readFrame(input)
            if (frame.first == 0x88) return CloseReply(beforeReply, frame, input.read())
            beforeReply += frame
        }
    }

    private fun upgrade(peer: Socket): DataInputStream {
        peer.soTimeout = 5_000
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
