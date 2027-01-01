package com.lumenopen.lumenbox.relay

import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.PairingCodeDescription
import com.lumenopen.lumenbox.generated.models.DeviceTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

interface RelayWebSocket {
    fun sendText(text: String)
    fun sendBinary(bytes: ByteArray)
    fun onText(listener: (String) -> Unit)
    fun onBinary(listener: (ByteArray) -> Unit)
    fun onClose(listener: (code: Int, reason: String) -> Unit)
    fun close(code: Int = 1000, reason: String = "Normal closure")
}

fun interface RelayWebSocketFactory {
    suspend fun connect(url: String, connectTimeoutMillis: Long): RelayWebSocket
}

/**
 * Pure RFC 6455 WebSocket client over standard `java.net.Socket` / `javax.net.ssl.SSLSocketFactory`.
 *
 * - Compatible with Android API 28–35 and OpenJDK 17 (`String(bytes, StandardCharsets.US_ASCII)`).
 * - Enforces [connectTimeoutMillis] as a total wall-clock deadline across TCP connect, TLS handshake,
 *   and HTTP 101 header reads, closing the in-progress socket immediately on cancellation or expiry.
 * - Caps both individual frames and reassembled fragmented messages at 32 MiB before buffering.
 * - Immediately fires `onClose(1006, ...)` on raw TCP `FIN`/`RST` when no WebSocket Close frame arrived.
 */
class SocketRelayWebSocketFactory(
    private val sslSocketFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    private val startOnBinary: Boolean = false,
    private val heartbeatMillis: Long = 30_000,
) : RelayWebSocketFactory {
    companion object {
        private const val MAX_MESSAGE_BYTES: Long = 32L * 1024L * 1024L
    }

    private val random = SecureRandom()

    private data class OutboundFrame(val opcode: Int, val payload: ByteArray, val onWritten: (() -> Unit)? = null)

    private data class CloseState(val code: Int, val reason: String, val reply: ByteArray?)

    private fun remainingMillisOrThrow(deadlineNano: Long): Int {
        val remNs = deadlineNano - System.nanoTime()
        if (remNs <= 0L) {
            throw SocketTimeoutException("WebSocket connect/upgrade exceeded total deadline")
        }
        return TimeUnit.NANOSECONDS.toMillis(remNs).coerceAtLeast(1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    override suspend fun connect(url: String, connectTimeoutMillis: Long): RelayWebSocket {
        val callerJob = currentCoroutineContext().job
        val deadlineNano = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(connectTimeoutMillis.coerceAtLeast(1L))
        val rawSocket = Socket()
        val handedOff = AtomicBoolean(false)
        val cancelHandle = callerJob.invokeOnCompletion { cause ->
            if (cause != null && !handedOff.get()) {
                runCatching { rawSocket.close() }
            }
        }

        return try {
            val ws = withContext(Dispatchers.IO) {
                val uri = URI.create(url)
                val scheme = uri.scheme?.lowercase()
                    ?: throw NoiseRelayException("ws_invalid_url", "Missing scheme in $url")
                val isTls = when (scheme) {
                    "wss" -> true
                    "ws" -> false
                    else -> throw NoiseRelayException("ws_invalid_url", "Unsupported WebSocket scheme: $scheme")
                }
                val host = uri.host ?: throw NoiseRelayException("ws_invalid_url", "Missing host in $url")
                val port = if (uri.port > 0) uri.port else if (isTls) 443 else 80
                val pathAndQuery = buildString {
                    append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
                    if (!uri.rawQuery.isNullOrEmpty()) {
                        append('?')
                        append(uri.rawQuery)
                    }
                }

                rawSocket.tcpNoDelay = true
                rawSocket.connect(InetSocketAddress(host, port), remainingMillisOrThrow(deadlineNano))

                val socket: Socket = if (isTls) {
                    (sslSocketFactory.createSocket(rawSocket, host, port, true) as SSLSocket).apply {
                        sslParameters = sslParameters.also { params: SSLParameters ->
                            params.endpointIdentificationAlgorithm = "HTTPS"
                            runCatching { params.serverNames = listOf(SNIHostName(host)) }
                        }
                        soTimeout = remainingMillisOrThrow(deadlineNano)
                        startHandshake()
                    }
                } else {
                    rawSocket
                }

                try {
                    val secKey = newUpgradeKey()
                    val hostHeader = if ((isTls && port == 443) || (!isTls && port == 80)) host else "$host:$port"
                    val out = socket.getOutputStream()
                    val req = (
                        "GET $pathAndQuery HTTP/1.1\r\n" +
                            "Host: $hostHeader\r\n" +
                            "Upgrade: websocket\r\n" +
                            "Connection: Upgrade\r\n" +
                            "Sec-WebSocket-Key: $secKey\r\n" +
                            "Sec-WebSocket-Version: 13\r\n\r\n"
                        ).toByteArray(StandardCharsets.US_ASCII)
                    out.write(req)
                    out.flush()

                    val input = BufferedInputStream(socket.getInputStream())
                    checkUpgrade(readHttpHeaderBlock(input) {
                        socket.soTimeout = remainingMillisOrThrow(deadlineNano)
                    }, secKey)
                    socket.soTimeout = 0

                    createWebSocket(input, out, socket::close, heartbeat = true)
                } catch (inner: Throwable) {
                    runCatching { socket.close() }
                    throw inner
                }
            }

            if (!callerJob.isActive) {
                withContext(NonCancellable) { ws.close(1000, "Cancelled during handoff") }
                callerJob.ensureActive()
            }
            handedOff.set(true)
            ws
        } catch (e: CancellationException) {
            runCatching { rawSocket.close() }
            throw e
        } catch (e: Throwable) {
            runCatching { rawSocket.close() }
            if (e is NoiseRelayException) throw e
            throw NoiseRelayException("ws_connect_failed", "WebSocket connection failed: ${e.message}", e)
        } finally {
            cancelHandle.dispose()
        }
    }

    internal suspend fun connectThroughRelay(mux: RelayMux, path: String, timeoutMillis: Long): RelayWebSocket {
        val key = newUpgradeKey()
        val stream = mux.openStream(
            VirtualStreamRequest(
                target = StreamTarget.VNC_RO,
                path = path,
                headers = mapOf("Sec-WebSocket-Key" to key, "Sec-WebSocket-Version" to "13"),
                manualWindow = true,
            )
        )
        val chunks = Channel<ByteArray>(Channel.UNLIMITED)
        stream.onData { bytes, _ -> if (bytes.isNotEmpty()) chunks.trySend(bytes) }
        stream.onClose { chunks.close() }
        val input = object : InputStream() {
            private var chunk = ByteArray(0)
            private var offset = 0

            private fun ready(): Boolean {
                if (offset < chunk.size) return true
                chunk = runBlocking { chunks.receiveCatching().getOrNull() } ?: return false
                offset = 0
                return true
            }

            override fun read(): Int {
                if (!ready()) return -1
                return (chunk[offset++].toInt() and 0xff).also { stream.acknowledgeRead(1) }
            }

            override fun read(bytes: ByteArray, start: Int, length: Int): Int {
                if (length == 0) return 0
                if (!ready()) return -1
                val count = minOf(length, chunk.size - offset)
                chunk.copyInto(bytes, start, offset, offset + count)
                offset += count
                stream.acknowledgeRead(count)
                return count
            }
        }.buffered()
        val out = object : OutputStream() {
            override fun write(value: Int) = write(byteArrayOf(value.toByte()))

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                runBlocking { stream.send(bytes.copyOfRange(offset, offset + length), binary = true) }
            }
        }.buffered()
        try {
            withContext(Dispatchers.IO) {
                withTimeout(timeoutMillis) {
                    runInterruptible { checkUpgrade(readHttpHeaderBlock(input), key) }
                }
            }
            return createWebSocket(input, out, stream::close)
        } catch (error: Throwable) {
            stream.close()
            throw error
        }
    }

    private fun newUpgradeKey(): String =
        Base64.getEncoder().encodeToString(ByteArray(16).also(random::nextBytes))

    private fun checkUpgrade(headers: String, key: String) {
        if (headers.lineSequence().firstOrNull()?.split(' ')?.take(2) != listOf("HTTP/1.1", "101")) {
            throw NoiseRelayException("ws_upgrade_failed", "Expected HTTP 101 Switching Protocols")
        }
        val expected = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(StandardCharsets.US_ASCII))
        )
        val actual = headers.lineSequence()
            .firstOrNull { it.startsWith("Sec-WebSocket-Accept:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
        if (actual != expected) throw NoiseRelayException("ws_upgrade_failed", "Invalid Sec-WebSocket-Accept header")
    }

    private fun createWebSocket(
        input: InputStream,
        out: OutputStream,
        closeTransport: () -> Unit,
        heartbeat: Boolean = false,
    ): RelayWebSocket {
        val textListeners = CopyOnWriteArrayList<(String) -> Unit>()
        val binaryListeners = CopyOnWriteArrayList<(ByteArray) -> Unit>()
        val closeListeners = CopyOnWriteArrayList<(Int, String) -> Unit>()
        val outbound = Channel<OutboundFrame>(Channel.UNLIMITED)
        val pendingPong = AtomicReference<ByteArray?>(null)
        val pongReady = OutboundFrame(0xA, byteArrayOf())
        val closed = AtomicReference<CloseState?>(null)
        val stopped = CompletableDeferred<Unit>()
        val received = AtomicBoolean(false)

        fun notifyCloseOnce(code: Int, reason: String, reply: ByteArray? = null) {
            if (closed.compareAndSet(null, CloseState(code, reason, reply))) {
                stopped.complete(Unit)
                outbound.cancel()
                pendingPong.set(null)
                if (reply == null) runCatching(closeTransport)
                closeListeners.forEach { if (closeListeners.remove(it)) runCatching { it(code, reason) } }
            }
        }

        fun writeMaskedFrame(opcode: Int, payload: ByteArray) {
            val mask = ByteArray(4).also { random.nextBytes(it) }
            val header = ByteArrayOutputStream(14)
            header.write(0x80 or (opcode and 0x0f))
            when {
                payload.size < 126 -> header.write(0x80 or payload.size)
                payload.size <= 65_535 -> {
                    header.write(0x80 or 126)
                    header.write((payload.size ushr 8) and 0xff)
                    header.write(payload.size and 0xff)
                }
                else -> {
                    header.write(0x80 or 127)
                    val len = payload.size.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        header.write(((len ushr shift) and 0xffL).toInt())
                    }
                }
            }
            header.write(mask)
            val masked = ByteArray(payload.size)
            for (i in payload.indices) {
                masked[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            }
            out.write(header.toByteArray())
            if (masked.isNotEmpty()) out.write(masked)
            out.flush()
        }

        fun enqueueClose(payload: ByteArray, code: Int, reason: String) {
            outbound.trySend(OutboundFrame(0x8, payload) { notifyCloseOnce(code, reason) })
            outbound.close()
        }

        CoroutineScope(Dispatchers.IO).launch {
            var closeWritten = false
            try {
                while (true) {
                    val frame = outbound.receiveCatching().getOrNull() ?: break
                    if (closed.get() != null) break
                    val payload = if (frame === pongReady) pendingPong.getAndSet(null) ?: continue else frame.payload
                    writeMaskedFrame(frame.opcode, payload)
                    closeWritten = frame.opcode == 0x8
                    frame.onWritten?.invoke()
                }
                closed.get()?.reply?.let { reply ->
                    if (!closeWritten) writeMaskedFrame(0x8, reply)
                }
            } catch (err: Exception) {
                notifyCloseOnce(1006, err.message ?: "Write failed")
            } finally {
                runCatching(closeTransport)
            }
        }

        // Only the physical socket needs a heartbeat. A nested desktop stream uses its parent.
        if (heartbeat) CoroutineScope(Dispatchers.IO).launch {
            var probing = false
            while (withTimeoutOrNull(heartbeatMillis) { stopped.await() } == null) {
                if (received.getAndSet(false)) {
                    probing = false
                } else if (probing || outbound.trySend(OutboundFrame(0x9, byteArrayOf())).isFailure) {
                    notifyCloseOnce(1006, "WebSocket heartbeat timed out")
                    break
                } else {
                    probing = true
                }
            }
        }

        val reader = thread(start = !startOnBinary, isDaemon = true, name = "lumenbox-ws-reader") {
            var fragOpcode = -1
            val fragBuffer = ByteArrayOutputStream()
            try {
                while (closed.get() == null) {
                    val b0 = input.read()
                    if (b0 < 0) {
                        notifyCloseOnce(1006, "Abnormal EOF without WebSocket Close frame")
                        break
                    }
                    val b1 = input.read()
                    if (b1 < 0) {
                        notifyCloseOnce(1006, "Truncated WebSocket frame header")
                        break
                    }
                    val fin = (b0 and 0x80) != 0
                    val opcode = b0 and 0x0f
                    val isMasked = (b1 and 0x80) != 0
                    var len = (b1 and 0x7f).toLong()
                    if (opcode >= 0x8 && (!fin || len > 125)) {
                        notifyCloseOnce(1002, "Invalid WebSocket control frame")
                        break
                    }
                    if (len == 126L) {
                        val ext = readExactBytes(input, 2)
                        len = (((ext[0].toInt() and 0xff) shl 8) or (ext[1].toInt() and 0xff)).toLong()
                    } else if (len == 127L) {
                        val ext = readExactBytes(input, 8)
                        len = 0L
                        for (i in 0 until 8) len = (len shl 8) or (ext[i].toLong() and 0xffL)
                    }
                    if (len < 0L || len > MAX_MESSAGE_BYTES) {
                        notifyCloseOnce(1009, "Frame exceeds 32 MiB safety cap")
                        break
                    }
                    val mask = if (isMasked) readExactBytes(input, 4) else null
                    val payload = readExactBytes(input, len.toInt())
                    if (mask != null) {
                        for (i in payload.indices) {
                            payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
                        }
                    }

                    received.set(true)
                    when (opcode) {
                        0x0 -> { // Continuation
                            if (fragOpcode < 0) {
                                notifyCloseOnce(1002, "Unexpected continuation frame")
                                break
                            }
                            if (fragBuffer.size().toLong() + payload.size.toLong() > MAX_MESSAGE_BYTES) {
                                notifyCloseOnce(1009, "Fragmented message exceeds 32 MiB safety cap")
                                break
                            }
                            fragBuffer.write(payload)
                            if (fin) {
                                val full = fragBuffer.toByteArray()
                                val completedOp = fragOpcode
                                fragOpcode = -1
                                fragBuffer.reset()
                                if (completedOp == 0x1) {
                                    val txt = String(full, StandardCharsets.UTF_8)
                                    textListeners.forEach { it(txt) }
                                } else if (completedOp == 0x2) {
                                    binaryListeners.forEach { it(full) }
                                }
                            }
                        }
                        0x1, 0x2 -> {
                            if (fin) {
                                if (opcode == 0x1) {
                                    val txt = String(payload, StandardCharsets.UTF_8)
                                    textListeners.forEach { it(txt) }
                                } else {
                                    binaryListeners.forEach { it(payload) }
                                }
                            } else {
                                fragOpcode = opcode
                                fragBuffer.reset()
                                fragBuffer.write(payload)
                            }
                        }
                        0x8 -> { // Close
                            val closeCode = if (payload.size >= 2) {
                                ((payload[0].toInt() and 0xff) shl 8) or (payload[1].toInt() and 0xff)
                            } else {
                                1000
                            }
                            val closeReason = if (payload.size > 2) {
                                String(payload, 2, payload.size - 2, StandardCharsets.UTF_8)
                            } else {
                                ""
                            }
                            notifyCloseOnce(closeCode, closeReason, reply = payload)
                            break
                        }
                        0x9 -> { // Ping -> Pong
                            if (pendingPong.getAndSet(payload) == null && outbound.trySend(pongReady).isFailure) {
                                pendingPong.set(null)
                            }
                        }
                        0xA -> Unit // Pong
                    }
                }
            } catch (err: Throwable) {
                notifyCloseOnce(1006, err.message ?: "Socket read failed")
            }
        }

        val readerStarted = AtomicBoolean(!startOnBinary)
        return object : RelayWebSocket {
            override fun sendText(text: String) {
                outbound.trySend(OutboundFrame(0x1, text.toByteArray(StandardCharsets.UTF_8)))
            }

            override fun sendBinary(bytes: ByteArray) {
                outbound.trySend(OutboundFrame(0x2, bytes.copyOf()))
            }

            override fun onText(listener: (String) -> Unit) {
                textListeners.add(listener)
            }

            override fun onBinary(listener: (ByteArray) -> Unit) {
                binaryListeners.add(listener)
                if (readerStarted.compareAndSet(false, true)) reader.start()
            }

            override fun onClose(listener: (code: Int, reason: String) -> Unit) {
                closeListeners.add(listener)
                val state = closed.get()
                if (state != null && closeListeners.remove(listener)) {
                    listener(state.code, state.reason)
                }
            }

            override fun close(code: Int, reason: String) {
                val reasonBytes = reason.toByteArray(StandardCharsets.UTF_8)
                val body = ByteArray(2 + reasonBytes.size)
                body[0] = ((code ushr 8) and 0xff).toByte()
                body[1] = (code and 0xff).toByte()
                System.arraycopy(reasonBytes, 0, body, 2, reasonBytes.size)
                enqueueClose(body, code, reason)
            }
        }
    }

    private fun readHttpHeaderBlock(input: InputStream, beforeRead: () -> Unit = {}): String {
        val buf = ByteArrayOutputStream(512)
        var matched = 0
        while (buf.size() < 16_384) {
            beforeRead()
            val b = input.read()
            if (b < 0) throw EOFException("EOF while reading WebSocket upgrade headers")
            buf.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            // Use API 19+ String(byte[], Charset) constructor so Android 28–32 never hits API 33 ByteArrayOutputStream.toString(Charset)
            if (matched == 4) return String(buf.toByteArray(), StandardCharsets.US_ASCII)
        }
        throw NoiseRelayException("ws_header_too_large", "WebSocket response headers exceeded 16 KiB")
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val r = input.read(out, offset, count - offset)
            if (r < 0) throw EOFException("Unexpected EOF inside WebSocket frame")
            offset += r
        }
        return out
    }
}

enum class TransportPathMode { DIRECT, RELAY }

data class PairingResult(
    val deviceId: String,
    val connId: String,
    val scopes: List<String>,
    val mode: TransportPathMode,
    val selectedUrl: String,
    /**
     * The device's first token pair, as the pairing answer carries it (`src/web/phone-relay.ts`,
     * `reply.tokens`; `docs/110 §3.2.1`): pairing is the sign-in, and every request in the sessions
     * that follow carries its access token as a bearer. Null from a server before INV-2327, which
     * asked for none.
     */
    val tokens: DeviceTokens? = null,
)

data class ConnectedPhoneSession(
    val mux: RelayMux,
    val deviceId: String,
    val scopes: List<String>,
    val mode: TransportPathMode,
    val selectedUrl: String,
    private val ws: RelayWebSocket,
) {
    fun close() {
        mux.close(authenticated = true)
        ws.close(1000, "Session closed")
    }
}

/**
 * Real WebSocket client connector for personal-mode `#fragment` QR pairing (`Noise_NK`) and
 * mutual zero-knowledge reconnection (`Noise_IK`) with LAN/tailnet direct-first candidate selection
 * (`docs/110 §3.1–§3.2`, `INV-2251`).
 */
class WebSocketRelayConnector(
    private val socketFactory: RelayWebSocketFactory = SocketRelayWebSocketFactory(),
    private val lanDiscovery: LanDiscoveryProvider = LanDiscoveryProvider.NONE,
    private val directProbeTimeoutMillis: Long = 1_200L,
    private val relayConnectTimeoutMillis: Long = 5_000L,
) {
    private companion object {
        /** The Mac closed the pairing socket with its refusal (`4003`): the code, or the question, was not taken. */
        const val HOST_REFUSED = "pair_refused"
    }

    private val b64Encoder = Base64.getUrlEncoder().withoutPadding()
    private val b64Decoder = Base64.getUrlDecoder()

    private suspend fun collectDirectCandidates(explicitDirectUrls: List<String>, routeId: String): List<String> {
        val discovered = runCatching {
            lanDiscovery.discoverDirectEndpoints(routeId, directProbeTimeoutMillis).map { it.wsUrl }
        }.getOrDefault(emptyList())
        return LinkedHashSet<String>().apply {
            addAll(discovered)
            addAll(explicitDirectUrls)
        }.toList()
    }

    private suspend fun openRelaySocket(relayUrl: String, routeId: String): RelayWebSocket {
        val relayWs = socketFactory.connect(relayUrl, relayConnectTimeoutMillis)
        val connected = CompletableDeferred<Unit>()
        relayWs.onText { text ->
            if (connected.isCompleted) return@onText
            val obj = parseJsonObjectOrNull(text) ?: return@onText
            when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                "client_connected" -> connected.complete(Unit)
                "relay_error" -> {
                    val reason = obj["reason"]?.jsonPrimitive?.contentOrNull ?: "unknown"
                    connected.completeExceptionally(
                        NoiseRelayException("relay_rejected", "Relay rejected client: $reason")
                    )
                }
            }
        }
        relayWs.onClose { code, reason ->
            if (!connected.isCompleted) {
                connected.completeExceptionally(
                    NoiseRelayException("relay_closed", "Relay closed before session ($code: $reason)")
                )
            }
        }
        relayWs.sendText(
            LumenBoxJson.default.encodeToString(
                JsonObject.serializer(),
                buildJsonObject {
                    put("type", "client_connect")
                    put("routeId", routeId)
                }
            )
        )
        try {
            withTimeout(relayConnectTimeoutMillis) { connected.await() }
        } catch (err: Throwable) {
            relayWs.close(1000, "Connect failed")
            throw err
        }
        return relayWs
    }

    /**
     * Pairs a phone with a single-use `#fragment` QR offer (`Noise_NK`).
     * Only falls back across candidates when connection fails BEFORE `pair_hello` is transmitted,
     * never replaying a potentially consumed one-time `pairSecret` after an ambiguous reply drop.
     */
    /**
     * @param stepUpKeyId with [stepUpPublicKey], the device's step-up signing key, registered with the
     * device as the pairing signs it in (`deviceOf` in `src/web/phone-relay.ts`); the server refuses
     * the pairing (`invalid_pair_request`) when the two do not go together.
     */
    suspend fun pairPhoneWithOffer(
        offer: ParsedPairingOffer,
        deviceKeypair: X25519Keypair,
        deviceName: String,
        platform: String = "android",
        stepUpKeyId: String? = null,
        stepUpPublicKey: String? = null,
    ): PairingResult {
        if ((stepUpKeyId == null) != (stepUpPublicKey == null)) {
            throw NoiseRelayException("invalid_pair_request", "stepUpKeyId and stepUpPublicKey go together")
        }
        val request = buildJsonObject {
            put("pairSecret", b64Encoder.encodeToString(offer.pairSecret))
            put("deviceStaticPub", b64Encoder.encodeToString(deviceKeypair.publicKey))
            put("deviceName", deviceName)
            put("platform", platform)
            stepUpKeyId?.let { put("stepUpKeyId", it) }
            stepUpPublicKey?.let { put("stepUpPublicKey", it) }
        }
        val answer = askHost(offer, request)
        val deviceId = answer.reply["deviceId"]?.jsonPrimitive?.contentOrNull
            ?: throw NoiseRelayException("invalid_pair_reply", "Missing deviceId")
        val connId = answer.reply["connId"]?.jsonPrimitive?.contentOrNull
            ?: throw NoiseRelayException("invalid_pair_reply", "Missing connId")
        val scopes = (answer.reply["scopes"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?: emptyList()
        // The pairing answer is where the device's first token pair comes from; a malformed
        // one is a failed pairing, never a device signed in with no tokens to show.
        val tokens = answer.reply["tokens"]?.let { element ->
            LumenBoxJson.default.decodeFromJsonElement(DeviceTokens.serializer(), element.jsonObject)
        }
        return PairingResult(deviceId, connId, scopes, answer.mode, answer.url, tokens)
    }

    /**
     * Asks the Mac what its QR code is, inside the same authenticated channel a pairing uses: the code is not
     * spent, and nothing of this phone is sent. Null from a Mac that does not say: one from before codes were
     * described refuses the question as it refuses any pairing with no key of the phone's, before it looks at the code.
     */
    suspend fun describeOffer(offer: ParsedPairingOffer): PairingCodeDescription? {
        val request = buildJsonObject {
            put("describe", true)
            put("pairSecret", b64Encoder.encodeToString(offer.pairSecret))
        }
        val answer = try {
            askHost(offer, request)
        } catch (err: NoiseRelayException) {
            // Over the direct path the refusal is not authenticated, and it does not have to be: all it does
            // is leave the Mac unnamed until it is paired.
            if (err.code == HOST_REFUSED) return null
            throw err
        }
        return LumenBoxJson.default.decodeFromJsonElement(PairingCodeDescription.serializer(), answer.reply)
    }

    private class HostAnswer(val reply: JsonObject, val mode: TransportPathMode, val url: String)

    /** One `pair_hello` with [request] inside (`Noise_NK`), and what the Mac said in `pair_ready`. */
    private suspend fun askHost(offer: ParsedPairingOffer, request: JsonObject): HostAnswer {
        var ws: RelayWebSocket? = null
        var selectedMode = TransportPathMode.RELAY
        var selectedUrl = offer.relayUrl

        for (candidate in collectDirectCandidates(offer.directUrls, offer.routeId)) {
            val directWs = runCatching {
                socketFactory.connect(candidate, directProbeTimeoutMillis)
            }.getOrNull()
            if (directWs != null) {
                ws = directWs
                selectedMode = TransportPathMode.DIRECT
                selectedUrl = candidate
                break
            }
        }
        if (ws == null) {
            ws = openRelaySocket(offer.relayUrl, offer.routeId)
            selectedMode = TransportPathMode.RELAY
            selectedUrl = offer.relayUrl
        }

        val activeWs = ws
        try {
            val reqJson = LumenBoxJson.default.encodeToString(JsonObject.serializer(), request)
                .toByteArray(StandardCharsets.UTF_8)

            val (msg1, state) = NoiseHandshakes.startNkInitiator(
                responderStaticPublicKey = offer.hostPublicKey,
                payload = reqJson,
            )

            val replyDeferred = CompletableDeferred<HostAnswer>()
            activeWs.onText { text ->
                if (replyDeferred.isCompleted) return@onText
                val env = parseJsonObjectOrNull(text) ?: return@onText
                if (env["type"]?.jsonPrimitive?.contentOrNull != "pair_ready") return@onText
                val msg2B64 = env["message"]?.jsonPrimitive?.contentOrNull ?: return@onText
                try {
                    val (plain, _) = state.completeMessage2(b64Decoder.decode(msg2B64))
                    val replyObj = parseJsonObjectOrNull(String(plain, StandardCharsets.UTF_8))
                        ?: throw NoiseRelayException("invalid_pair_reply", "Malformed pairing reply JSON")
                    replyDeferred.complete(HostAnswer(replyObj, selectedMode, selectedUrl))
                } catch (err: Throwable) {
                    replyDeferred.completeExceptionally(err)
                }
            }
            activeWs.onClose { code, reason ->
                if (!replyDeferred.isCompleted) {
                    replyDeferred.completeExceptionally(
                        NoiseRelayException(if (code == 4003) HOST_REFUSED else "pair_closed", "Pairing socket closed ($code: $reason)")
                    )
                }
            }

            activeWs.sendText(
                LumenBoxJson.default.encodeToString(
                    JsonObject.serializer(),
                    buildJsonObject {
                        put("type", "pair_hello")
                        put("message", b64Encoder.encodeToString(msg1))
                    }
                )
            )
            return withTimeout(relayConnectTimeoutMillis) { replyDeferred.await() }
        } finally {
            activeWs.close(1000, "Pairing complete")
        }
    }

    private suspend fun handshakeIkOverSocket(
        ws: RelayWebSocket,
        mode: TransportPathMode,
        selectedUrl: String,
        timeoutMillis: Long,
        hostPublicKey: ByteArray,
        deviceKeypair: X25519Keypair,
        initialWindowBytes: Int,
        autoReplenishStreamWindow: Boolean,
        onHostSleeping: ((HostSleepingInfo) -> Unit)?,
        onDirectCandidates: ((DirectCandidatesInfo) -> Unit)?,
        onRelayConfig: ((RelayConfigInfo) -> Unit)? = null,
    ): ConnectedPhoneSession {
        val (msg1, state) = NoiseHandshakes.startIkInitiator(
            initiatorStaticKeypair = deviceKeypair,
            responderStaticPublicKey = hostPublicKey,
        )

        val sessionDeferred = CompletableDeferred<ConnectedPhoneSession>()
        ws.onText { text ->
            if (sessionDeferred.isCompleted) return@onText
            val env = parseJsonObjectOrNull(text) ?: return@onText
            when (env["type"]?.jsonPrimitive?.contentOrNull) {
                "host_offline" -> {
                    sessionDeferred.completeExceptionally(
                        NoiseRelayException("host_offline", "Host went offline during handshake")
                    )
                }
                "ik_ready" -> {
                    val msg2B64 = env["message"]?.jsonPrimitive?.contentOrNull ?: return@onText
                    try {
                        val (plain, noiseSession) = state.completeMessage2(b64Decoder.decode(msg2B64))
                        val infoObj = parseJsonObjectOrNull(String(plain, StandardCharsets.UTF_8))
                            ?: throw NoiseRelayException("invalid_ik_reply", "Malformed Noise_IK admission JSON")
                        val deviceId = infoObj["deviceId"]?.jsonPrimitive?.contentOrNull
                            ?: throw NoiseRelayException("invalid_ik_reply", "Missing deviceId")
                        val scopes = (infoObj["scopes"] as? JsonArray)
                            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                            ?: emptyList()

                        val mux = RelayMux(
                            role = RelayMux.Role.CLIENT,
                            session = noiseSession,
                            sendWire = { wire -> ws.sendBinary(wire) },
                            initialWindowBytes = initialWindowBytes,
                            autoReplenishStreamWindow = autoReplenishStreamWindow,
                            onHostSleeping = onHostSleeping,
                            onDirectCandidates = onDirectCandidates,
                            onRelayConfig = onRelayConfig,
                            onProtocolError = { ws.close(4003, "Encrypted record verification failed") },
                        )
                        ws.onBinary { bytes -> mux.receiveWire(bytes) }
                        ws.onClose { code, reason ->
                            mux.close(
                                reason = NoiseRelayException(
                                    "truncated_stream",
                                    "Transport socket closed ($code: $reason)"
                                ),
                                authenticated = false,
                            )
                        }
                        sessionDeferred.complete(
                            ConnectedPhoneSession(mux, deviceId, scopes, mode, selectedUrl, ws)
                        )
                    } catch (err: Throwable) {
                        ws.close(4003, "Handshake verification failed")
                        sessionDeferred.completeExceptionally(err)
                    }
                }
            }
        }
        ws.onClose { code, reason ->
            if (!sessionDeferred.isCompleted) {
                sessionDeferred.completeExceptionally(
                    NoiseRelayException("ik_rejected", "Noise_IK closed ($code: $reason)")
                )
            }
        }

        ws.sendText(
            LumenBoxJson.default.encodeToString(
                JsonObject.serializer(),
                buildJsonObject {
                    put("type", "ik_hello")
                    put("message", b64Encoder.encodeToString(msg1))
                }
            )
        )

        return try {
            withTimeout(timeoutMillis) { sessionDeferred.await() }
        } catch (err: Throwable) {
            ws.close(1000, "Handshake failed")
            throw err
        }
    }

    /**
     * Reconnects a paired phone via `Noise_IK`: commits to a `DIRECT` candidate only after full
     * `Noise_IK` admission succeeds, falling back to the next candidate or [relayUrl] if an obsolete
     * LAN endpoint upgrades WebSocket and drops before `ik_ready`.
     */
    suspend fun connectPhoneIk(
        hostPublicKey: ByteArray,
        deviceKeypair: X25519Keypair,
        relayUrl: String,
        routeId: String,
        directUrls: List<String> = emptyList(),
        initialWindowBytes: Int = RelayMux.DEFAULT_INITIAL_WINDOW_BYTES,
        autoReplenishStreamWindow: Boolean = true,
        onHostSleeping: ((HostSleepingInfo) -> Unit)? = null,
        onDirectCandidates: ((DirectCandidatesInfo) -> Unit)? = null,
        onRelayConfig: ((RelayConfigInfo) -> Unit)? = null,
    ): ConnectedPhoneSession {
        connectDirectOnly(
            hostPublicKey = hostPublicKey,
            deviceKeypair = deviceKeypair,
            routeId = routeId,
            directUrls = directUrls,
            initialWindowBytes = initialWindowBytes,
            autoReplenishStreamWindow = autoReplenishStreamWindow,
            onHostSleeping = onHostSleeping,
            onDirectCandidates = onDirectCandidates,
            onRelayConfig = onRelayConfig,
        )?.let { return it }

        if (relayUrl.isEmpty()) throw NoiseRelayException("host_offline", "No direct path to the Mac")
        val relayWs = openRelaySocket(relayUrl, routeId)
        return handshakeIkOverSocket(
            ws = relayWs,
            mode = TransportPathMode.RELAY,
            selectedUrl = relayUrl,
            timeoutMillis = relayConnectTimeoutMillis,
            hostPublicKey = hostPublicKey,
            deviceKeypair = deviceKeypair,
            initialWindowBytes = initialWindowBytes,
            autoReplenishStreamWindow = autoReplenishStreamWindow,
            onHostSleeping = onHostSleeping,
            onDirectCandidates = onDirectCandidates,
            onRelayConfig = onRelayConfig,
        )
    }

    /**
     * Probes only direct candidates (NSD discovery + [extraDirectUrls] + [directUrls]) without
     * falling back to the relay. Used for background make-before-break relay-to-direct upgrades.
     */
    suspend fun connectDirectOnly(
        hostPublicKey: ByteArray,
        deviceKeypair: X25519Keypair,
        routeId: String,
        directUrls: List<String> = emptyList(),
        extraDirectUrls: List<String> = emptyList(),
        initialWindowBytes: Int = RelayMux.DEFAULT_INITIAL_WINDOW_BYTES,
        autoReplenishStreamWindow: Boolean = true,
        onHostSleeping: ((HostSleepingInfo) -> Unit)? = null,
        onDirectCandidates: ((DirectCandidatesInfo) -> Unit)? = null,
        onRelayConfig: ((RelayConfigInfo) -> Unit)? = null,
    ): ConnectedPhoneSession? {
        val mergedExplicit = LinkedHashSet<String>().apply {
            addAll(extraDirectUrls)
            addAll(directUrls)
        }.toList()
        for (candidate in collectDirectCandidates(mergedExplicit, routeId)) {
            val directSession = runCatching {
                val ws = socketFactory.connect(candidate, directProbeTimeoutMillis)
                handshakeIkOverSocket(
                    ws = ws,
                    mode = TransportPathMode.DIRECT,
                    selectedUrl = candidate,
                    timeoutMillis = directProbeTimeoutMillis,
                    hostPublicKey = hostPublicKey,
                    deviceKeypair = deviceKeypair,
                    initialWindowBytes = initialWindowBytes,
                    autoReplenishStreamWindow = autoReplenishStreamWindow,
                    onHostSleeping = onHostSleeping,
                    onDirectCandidates = onDirectCandidates,
                    onRelayConfig = onRelayConfig,
                )
            }.getOrNull()
            if (directSession != null) return directSession
        }
        return null
    }

    private fun parseJsonObjectOrNull(text: String): JsonObject? =
        runCatching { LumenBoxJson.default.parseToJsonElement(text).jsonObject }.getOrNull()
}
