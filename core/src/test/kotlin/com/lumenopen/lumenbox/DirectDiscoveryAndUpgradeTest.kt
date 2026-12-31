package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.relay.DirectCandidateValidator
import com.lumenopen.lumenbox.relay.DirectCandidatesInfo
import com.lumenopen.lumenbox.relay.HostMuxHandlers
import com.lumenopen.lumenbox.relay.LanDirectPath
import com.lumenopen.lumenbox.relay.NoiseHandshakes
import com.lumenopen.lumenbox.relay.NoiseRelayException
import com.lumenopen.lumenbox.relay.NoiseSymmetricState
import com.lumenopen.lumenbox.relay.NoiseTransportSession
import com.lumenopen.lumenbox.relay.RelayMux
import com.lumenopen.lumenbox.relay.TransportPathMode
import com.lumenopen.lumenbox.relay.VirtualHttpRequest
import com.lumenopen.lumenbox.relay.VirtualHttpResponse
import com.lumenopen.lumenbox.relay.WebSocketRelayConnector
import com.lumenopen.lumenbox.relay.X25519Curve
import com.lumenopen.lumenbox.relay.X25519Keypair
import com.lumenopen.lumenbox.session.PersonalMacSessionCoordinator
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.TransportRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

private class DirectUpgradeWsServer(
    private val onConnection: (Conn) -> Unit,
) : AutoCloseable {
    private val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val url: String = "ws://127.0.0.1:${serverSocket.localPort}/direct"
    @Volatile
    private var running = true
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()

    init {
        thread(isDaemon = true, name = "upgrade-ws-accept") {
            while (running) {
                val sock = try { serverSocket.accept() } catch (_: Throwable) { break }
                sockets.add(sock)
                thread(isDaemon = true, name = "upgrade-ws-conn") { handleSocket(sock) }
            }
        }
    }

    class Conn(private val socket: Socket, private val out: OutputStream) {
        private val writeLock = Any()
        var onText: ((String) -> Unit)? = null
        var onBinary: ((ByteArray) -> Unit)? = null

        fun sendText(text: String) = sendFrame(0x1, text.toByteArray(StandardCharsets.UTF_8))
        fun sendBinary(bytes: ByteArray) = sendFrame(0x2, bytes)

        private fun sendFrame(opcode: Int, payload: ByteArray) {
            synchronized(writeLock) {
                val header = ByteArrayOutputStream()
                header.write(0x80 or opcode)
                when {
                    payload.size < 126 -> header.write(payload.size)
                    payload.size <= 65_535 -> {
                        header.write(126)
                        header.write((payload.size ushr 8) and 0xff)
                        header.write(payload.size and 0xff)
                    }
                    else -> {
                        header.write(127)
                        for (shift in 56 downTo 0 step 8) {
                            header.write(((payload.size.toLong() ushr shift) and 0xff).toInt())
                        }
                    }
                }
                out.write(header.toByteArray())
                out.write(payload)
                out.flush()
            }
        }
    }

    private fun handleSocket(socket: Socket) {
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val out = socket.getOutputStream()
            val req = readHeaders(input)
            val keyLine = req.lines().firstOrNull { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) } ?: return
            val wsKey = keyLine.substringAfter(':').trim()
            val accept = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-1")
                    .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(StandardCharsets.US_ASCII))
            )
            out.write(
                (
                    "HTTP/1.1 101 Switching Protocols\r\n" +
                        "Upgrade: websocket\r\n" +
                        "Connection: Upgrade\r\n" +
                        "Sec-WebSocket-Accept: $accept\r\n\r\n"
                    ).toByteArray(StandardCharsets.US_ASCII)
            )
            out.flush()

            val conn = Conn(socket, out)
            onConnection(conn)
            while (running && !socket.isClosed) {
                val b0 = input.read()
                if (b0 == -1) break
                val b1 = input.read()
                if (b1 == -1) break
                val opcode = b0 and 0x0f
                val masked = (b1 and 0x80) != 0
                var len = (b1 and 0x7f).toLong()
                if (len == 126L) {
                    len = ((input.read() and 0xff) shl 8 or (input.read() and 0xff)).toLong()
                } else if (len == 127L) {
                    len = 0L
                    repeat(8) { len = (len shl 8) or (input.read().toLong() and 0xffL) }
                }
                val mask = if (masked) readExact(input, 4) else null
                val payload = readExact(input, len.toInt())
                if (mask != null) {
                    for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
                when (opcode) {
                    0x1 -> conn.onText?.invoke(String(payload, StandardCharsets.UTF_8))
                    0x2 -> conn.onBinary?.invoke(payload)
                    0x8 -> break
                }
            }
        } catch (_: Throwable) {
            // Test server teardown.
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun readHeaders(input: InputStream): String {
        val out = ByteArrayOutputStream()
        var matched = 0
        while (true) {
            val b = input.read()
            if (b == -1) break
            out.write(b)
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                else -> 0
            }
            if (matched == 4) break
        }
        return String(out.toByteArray(), StandardCharsets.US_ASCII)
    }

    private fun readExact(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var offset = 0
        while (offset < n) {
            val got = input.read(buf, offset, n - offset)
            if (got < 0) throw java.io.EOFException()
            offset += got
        }
        return buf
    }

    override fun close() {
        running = false
        runCatching { serverSocket.close() }
        sockets.forEach { runCatching { it.close() } }
    }
}

private fun respondNkUpgrade(
    hostKeypair: X25519Keypair,
    message1: ByteArray,
    replyPayload: (ByteArray) -> ByteArray,
): ByteArray {
    val sym = NoiseSymmetricState(NoiseHandshakes.NK_PROTOCOL_NAME)
    sym.mixHash(NoiseHandshakes.DEFAULT_PROLOGUE)
    sym.mixHash(hostKeypair.publicKey)
    val clientEph = message1.copyOfRange(0, 32)
    sym.mixHash(clientEph)
    sym.mixKey(X25519Curve.diffieHellman(hostKeypair.privateKey, clientEph))
    val clientPlain = sym.decryptAndHash(message1.copyOfRange(32, message1.size))
    val hostEph = X25519Keypair.generate()
    sym.mixHash(hostEph.publicKey)
    sym.mixKey(X25519Curve.diffieHellman(hostEph.privateKey, clientEph))
    val encReply = sym.encryptAndHash(replyPayload(clientPlain))
    return hostEph.publicKey + encReply
}

private fun respondIkUpgrade(
    hostKeypair: X25519Keypair,
    message1: ByteArray,
    admitClient: (ByteArray) -> ByteArray,
): Pair<ByteArray, NoiseTransportSession> {
    val sym = NoiseSymmetricState(NoiseHandshakes.IK_PROTOCOL_NAME)
    sym.mixHash(NoiseHandshakes.DEFAULT_PROLOGUE)
    sym.mixHash(hostKeypair.publicKey)
    val clientEph = message1.copyOfRange(0, 32)
    sym.mixHash(clientEph)
    sym.mixKey(X25519Curve.diffieHellman(hostKeypair.privateKey, clientEph))
    val clientStaticPub = sym.decryptAndHash(message1.copyOfRange(32, 80))
    sym.mixKey(X25519Curve.diffieHellman(hostKeypair.privateKey, clientStaticPub))
    sym.decryptAndHash(message1.copyOfRange(80, message1.size))
    val replyPlain = admitClient(clientStaticPub)
    val hostEph = X25519Keypair.generate()
    sym.mixHash(hostEph.publicKey)
    sym.mixKey(X25519Curve.diffieHellman(hostEph.privateKey, clientEph))
    sym.mixKey(X25519Curve.diffieHellman(hostEph.privateKey, clientStaticPub))
    val encReply = sym.encryptAndHash(replyPlain)
    val initSplit = sym.splitInitiator()
    val hostSession = NoiseTransportSession(send = initSplit.receive, receive = initSplit.send)
    return (hostEph.publicKey + encReply) to hostSession
}

class DirectDiscoveryAndUpgradeTest {

    @Test
    fun `LanDirectPath and DirectCandidateValidator enforce safe local and Tailscale targets`() {
        assertEquals("/direct", LanDirectPath.fromTxtRecord(null))
        assertEquals("/direct", LanDirectPath.fromTxtRecord("relative"))
        assertEquals("/custom", LanDirectPath.fromTxtRecord("/custom"))

        val lanIp = listOf(192, 168, 1, 42).joinToString(".")
        val rfc10Ip = listOf(10, 0, 0, 5).joinToString(".")
        val rfc172Ip = listOf(172, 16, 4, 9).joinToString(".")
        val cgnatIp = listOf(100, 88, 1, 9).joinToString(".")
        val tailnetHost = listOf("mac", "tail1234", "ts", "net").joinToString(".")

        assertTrue(DirectCandidateValidator.isAllowedDirectCandidate("ws://$lanIp:7799/direct"))
        assertTrue(DirectCandidateValidator.isAllowedDirectCandidate("ws://$rfc10Ip:7799/direct"))
        assertTrue(DirectCandidateValidator.isAllowedDirectCandidate("ws://$rfc172Ip:7799/direct"))
        assertTrue(DirectCandidateValidator.isAllowedDirectCandidate("ws://$cgnatIp:7799/direct"))
        assertTrue(DirectCandidateValidator.isAllowedDirectCandidate("wss://$tailnetHost:7799/direct"))
        assertTrue(DirectCandidateValidator.isAllowedDirectCandidate("ws://studio-mac.local:7799/direct"))
        assertFalse(DirectCandidateValidator.isAllowedDirectCandidate("ws://127.0.0.1:7799/direct"))
        assertTrue(DirectCandidateValidator.isAllowedDirectCandidate("ws://127.0.0.1:7799/direct", allowLoopback = true))
        assertFalse(DirectCandidateValidator.isAllowedDirectCandidate("ws://203.0.113.10:7799/direct"))
        assertFalse(DirectCandidateValidator.isAllowedDirectCandidate("wss://evil.example.com/direct"))
        assertFalse(DirectCandidateValidator.isAllowedDirectCandidate("https://$lanIp:7799/direct"))
        assertFalse(DirectCandidateValidator.isAllowedDirectCandidate("ws://$lanIp:7799/direct?x=1"))
    }

    @Test
    fun `direct-only Mac stays offline without dialing a fallback when discovery finds nothing`() = runBlocking {
        val connector = WebSocketRelayConnector(socketFactory = { _, _ -> error("Unexpected socket attempt") })
        val failure = runCatching {
            connector.connectPhoneIk(
                hostPublicKey = X25519Keypair.generate().publicKey,
                deviceKeypair = X25519Keypair.generate(),
                relayUrl = "",
                routeId = "rt_direct_only",
            )
        }.exceptionOrNull()
        assertEquals("host_offline", (failure as? NoiseRelayException)?.code)
    }

    @Test
    fun `PersonalMacSessionCoordinator upgrades relay session to direct on direct_candidates and persists filtered URLs`() = runBlocking {
        val b64Enc = Base64.getUrlEncoder().withoutPadding()
        val b64Dec = Base64.getUrlDecoder()
        val hostKp = X25519Keypair.generate()
        val pairSecret = ByteArray(32) { 0x44 }
        val registeredPub = AtomicReference<ByteArray?>(null)
        val latestRelayHostMux = AtomicReference<RelayMux?>(null)
        val relayDirectNotice = CompletableDeferred<DirectCandidatesInfo>()

        val handlers = object : HostMuxHandlers {
            override suspend fun onHttpRequest(req: VirtualHttpRequest, deviceId: String?): VirtualHttpResponse =
                VirtualHttpResponse(
                    status = 200,
                    headers = mapOf("content-type" to "application/json"),
                    body = """{"ok":true,"path":"${req.path}"}""".toByteArray(StandardCharsets.UTF_8),
                )
        }

        fun attachHost(conn: DirectUpgradeWsServer.Conn, isRelay: Boolean) {
            var mux: RelayMux? = null
            conn.onText = { text ->
                val obj = LumenBoxJson.default.parseToJsonElement(text).jsonObject
                when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                    "client_connect" -> if (isRelay) conn.sendText("""{"type":"client_connected"}""")
                    "pair_hello" -> {
                        val msg1 = b64Dec.decode(obj["message"]!!.jsonPrimitive.content)
                        val msg2 = respondNkUpgrade(hostKp, msg1) { payload ->
                            val req = LumenBoxJson.default.parseToJsonElement(String(payload, StandardCharsets.UTF_8)).jsonObject
                            registeredPub.set(b64Dec.decode(req["deviceStaticPub"]!!.jsonPrimitive.content))
                            """{"deviceId":"dev_android","connId":"conn_android","scopes":["chat:read"]}""".toByteArray(StandardCharsets.UTF_8)
                        }
                        conn.sendText("""{"type":"pair_ready","message":"${b64Enc.encodeToString(msg2)}"}""")
                    }
                    "ik_hello" -> {
                        val msg1 = b64Dec.decode(obj["message"]!!.jsonPrimitive.content)
                        val (msg2, session) = respondIkUpgrade(hostKp, msg1) { pub ->
                            require(pub.contentEquals(registeredPub.get())) { "Unregistered device" }
                            """{"deviceId":"dev_android","scopes":["chat:read"]}""".toByteArray(StandardCharsets.UTF_8)
                        }
                        val hostMux = RelayMux(
                            role = RelayMux.Role.HOST,
                            session = session,
                            sendWire = { wire -> conn.sendBinary(wire) },
                            handlers = handlers,
                            deviceId = "dev_android",
                        )
                        mux = hostMux
                        if (isRelay) latestRelayHostMux.set(hostMux)
                        conn.sendText("""{"type":"ik_ready","message":"${b64Enc.encodeToString(msg2)}"}""")
                    }
                }
            }
            conn.onBinary = { wire -> mux?.receiveWire(wire) }
        }

        val tmpDir = Files.createTempDirectory("lumenbox-android-upgrade").toFile()
        try {
            DirectUpgradeWsServer { attachHost(it, isRelay = true) }.use { relayServer ->
                DirectUpgradeWsServer { attachHost(it, isRelay = false) }.use { directServer ->
                    val vault = InMemoryKeyStoreVault()
                    val store = InstallationStore(vault, File(tmpDir, "inst"))
                    val coordinator = PersonalMacSessionCoordinator(
                        store = store,
                        connector = WebSocketRelayConnector(),
                        vault = vault,
                        lockDirectory = File(tmpDir, "locks"),
                        allowLoopbackCandidates = true,
                        upgradeDrainMillis = 50L,
                    )
                    try {
                        val offerUri =
                            "lumenbox://pair#hostPub=${b64Enc.encodeToString(hostKp.publicKey)}" +
                                "&relay=${relayServer.url}&route=rt_upgrade" +
                                "&pairSecret=${b64Enc.encodeToString(pairSecret)}"
                        val initial = coordinator.pairAndConnect(qrUri = offerUri, displayName = "Mac", deviceName = "Pixel")
                        assertEquals(TransportPathMode.RELAY, initial.mode)
                        assertTrue(coordinator.state.value is PersonalMacSessionState.Online)

                        val hostMux = latestRelayHostMux.get()!!
                        hostMux.notifyRelayConfig("wss://relay.example.com", revision = 1)
                        withTimeout(5_000) {
                            while (store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID)?.serverOriginOrRelayUrl != "wss://relay.example.com") delay(25)
                        }
                        hostMux.notifyRelayConfig(null, revision = 2)
                        hostMux.notifyRelayConfig("wss://relay.example.com", revision = 1)

                        // Host pushes an unsafe public IP plus the real direct URL over the active relay mux.
                        hostMux.notifyDirectCandidates(
                            urls = listOf("ws://203.0.113.10:7799/direct", directServer.url),
                            revision = 1,
                        )
                        relayDirectNotice.complete(DirectCandidatesInfo(version = 1, revision = 1, urls = listOf(directServer.url)))

                        withTimeout(5_000) {
                            while (true) {
                                val st = coordinator.state.value
                                if (st is PersonalMacSessionState.Online && st.mode == TransportPathMode.DIRECT) break
                                delay(25)
                            }
                        }

                        val upgraded = coordinator.state.value as PersonalMacSessionState.Online
                        assertEquals(TransportPathMode.DIRECT, upgraded.mode)
                        assertEquals(directServer.url, upgraded.selectedUrl)

                        // Filtered directUrls persisted to InstallationStore (public IP dropped).
                        val persisted = store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID)?.personalMetadata?.directUrls
                        assertEquals(listOf(directServer.url), persisted)

                        val restored = InstallationStore(vault, File(tmpDir, "inst")).findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID)!!
                        assertEquals("", restored.serverOriginOrRelayUrl)
                        assertEquals(listOf(directServer.url), restored.personalMetadata?.directUrls)
                        coordinator.closeActiveSession()
                        assertEquals(TransportPathMode.DIRECT, coordinator.reconnect().mode)

                        // API calls work after reconnecting directly without a relay.
                        val transport = coordinator.activeApiTransport()!!
                        val res = transport.send(TransportRequest(method = "GET", path = "/api/v1/me"))
                        assertEquals(200, res.statusCode)
                    } finally {
                        coordinator.shutdown()
                    }
                }
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
