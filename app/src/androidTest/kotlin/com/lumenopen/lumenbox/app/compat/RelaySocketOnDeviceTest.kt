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
        }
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
