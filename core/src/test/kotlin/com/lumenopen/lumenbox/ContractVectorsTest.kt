package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.conformance.NoiseConformance
import com.lumenopen.lumenbox.relay.DuplexRelayStream
import com.lumenopen.lumenbox.relay.HostMuxHandlers
import com.lumenopen.lumenbox.relay.HostSleepingInfo
import com.lumenopen.lumenbox.relay.NoiseHandshakes
import com.lumenopen.lumenbox.relay.NoiseCipherState
import com.lumenopen.lumenbox.relay.NoiseTransportSession
import com.lumenopen.lumenbox.relay.RecordFramer
import com.lumenopen.lumenbox.relay.RelayMux
import com.lumenopen.lumenbox.relay.StreamTarget
import com.lumenopen.lumenbox.relay.VirtualHttpRequest
import com.lumenopen.lumenbox.relay.VirtualHttpResponse
import com.lumenopen.lumenbox.relay.VirtualStreamRequest
import com.lumenopen.lumenbox.relay.X25519Keypair
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The crypto vectors of the vendored contract package (`vectors/`, docs/110 §6.1), replayed through
 * this app's own Noise, framing and multiplexer code — not the server's — as a client vending the
 * package is asked to do before it trusts what the package says.
 */
class ContractVectorsTest {
    private val packageDir: File = System.getProperty("lumenbox.contract.dir")
        ?.let { File(it) }
        ?: File("build").resolve("../../contracts/${com.lumenopen.lumenbox.contract.VendoredContract.PACKAGE_NAME}").canonicalFile
    private fun vector(name: String): String = File(packageDir, "vectors/$name.json").readText()

    @Test
    fun `the Noise specification's vectors, as the package keeps them`() {
        val counts = NoiseConformance.packageHandshakes(vector("noise-cacophony"))
        assertEquals(mapOf(NoiseConformance.NK to 1, NoiseConformance.IK to 1), counts)
    }

    @Test
    fun `the relay's own pairing and reconnect, from fixed keys, under this relay's prologue`() {
        val counts = NoiseConformance.packageHandshakes(vector("noise-relay"))
        assertEquals(mapOf(NoiseConformance.NK to 1, NoiseConformance.IK to 1), counts)
    }

    @Test
    fun `records are framed as the server frames them, at the chunk boundary, and refused as it refuses them`() {
        // Five records — among them 65,509 bytes in one full chunk and 65,510 in two — and two refusals.
        assertEquals(7, NoiseConformance.packageRecords(vector("records")))
    }

    /**
     * `mux.json`: a phone's and a host's multiplexer over the IK session of `noise-relay.json`,
     * each direction's cipher from nonce 0, a 16-byte window. The phone's side here is this app's
     * `RelayMux`; the host's side is this app's `RelayMux` too, answering as the transcript's host
     * did. Every record either sends is compared with the transcript byte for byte — ciphertext
     * included, since the keys and nonces are the transcript's — so the exchange only matches if
     * the control frames are written the same, the window is spent the same, and credit is returned
     * the same: the host gets 16 bytes through the 16-byte window, waits for the phone's
     * `window_update`, and goes on.
     */
    @Test
    fun `a whole multiplexed exchange comes out byte for byte as the server recorded it`() = runBlocking {
        val relay = Json.parseToJsonElement(vector("noise-relay")).jsonObject
        val ik = relay.getValue("vectors").jsonArray.map { it.jsonObject }.single { it.str("protocol") == NoiseConformance.IK }
        val messages = ik.getValue("messages").jsonArray.map { it.jsonObject }
        val (_, phoneSession) = NoiseHandshakes.startIkInitiator(
            initiatorStaticKeypair = X25519Keypair.fromPrivateSeed(NoiseConformance.hex(ik.str("initStatic"))),
            responderStaticPublicKey = NoiseConformance.hex(ik.str("respStaticPub")),
            prologue = NoiseConformance.hex(ik.str("prologue")),
            payload = NoiseConformance.hex(messages[0].str("payload")),
            ephemeralKeypair = X25519Keypair.fromPrivateSeed(NoiseConformance.hex(ik.str("initEphemeral"))),
        ).second.completeMessage2(NoiseConformance.hex(messages[1].str("ciphertext")))
        // The host is the other side of that session: its send is the phone's receive, and back.
        val hostSession = NoiseTransportSession(send = phoneSession.receive.copy(), receive = phoneSession.send.copy())

        val mux = Json.parseToJsonElement(vector("mux")).jsonObject
        val window = mux.getValue("windowBytes").jsonPrimitive.int
        val transcript = mux.getValue("records").jsonArray.map { it.jsonObject }
        fun bytesOf(record: JsonObject, key: String): ByteArray = NoiseConformance.hex(record.str(key))
        fun isData(record: JsonObject, from: String, streamId: String) =
            record.str("from") == from && record.str("kind") == "1" && record.str("streamId") == streamId
        val responseBody = transcript.single { isData(it, "host", "1") }.let { bytesOf(it, "data") }
        val streamChunks = transcript.filter { isData(it, "host", "3") }.map { bytesOf(it, "data") }
        val responseControl = transcript.single { it.str("from") == "host" && it["control"]?.jsonPrimitive?.content.orEmpty().contains("\"http_response\"") }
            .let { Json.parseToJsonElement(it.str("control")).jsonObject }

        val phoneWire = CopyOnWriteArrayList<ByteArray>()
        val hostWire = CopyOnWriteArrayList<ByteArray>()
        val seenByHost = CopyOnWriteArrayList<String>()
        val sleeping = CompletableDeferred<HostSleepingInfo>()

        val hostHandlers = object : HostMuxHandlers {
            override suspend fun onHttpRequest(req: VirtualHttpRequest, deviceId: String?): VirtualHttpResponse {
                seenByHost += "${req.method} ${req.path} ${req.headers} $deviceId"
                return VirtualHttpResponse(status = responseControl.getValue("status").jsonPrimitive.int, headers = mapOf("content-type" to "application/json"), body = responseBody)
            }

            override suspend fun onOpenStream(req: VirtualStreamRequest, stream: DuplexRelayStream, deviceId: String?) {
                seenByHost += "${req.target.wireName} ${req.path}"
                // 40 bytes through a 16-byte window: each send waits until the phone returns credit.
                for (chunk in streamChunks) stream.send(chunk, binary = true)
                stream.close()
            }
        }

        lateinit var phoneMux: RelayMux
        lateinit var hostMux: RelayMux
        phoneMux = RelayMux(
            role = RelayMux.Role.CLIENT,
            session = phoneSession,
            sendWire = { wire ->
                phoneWire += wire
                hostMux.receiveWire(wire)
            },
            initialWindowBytes = window,
            // Credit for a stream is returned when the test says so, not as soon as data arrives:
            // that is how the window is seen to run out, as it did for the server's phone.
            autoReplenishStreamWindow = false,
            onHostSleeping = { sleeping.complete(it) },
        )
        hostMux = RelayMux(
            role = RelayMux.Role.HOST,
            session = hostSession,
            sendWire = { wire ->
                hostWire += wire
                phoneMux.receiveWire(wire)
            },
            handlers = hostHandlers,
            deviceId = "dev-0001",
            initialWindowBytes = window,
        )

        withTimeout(30_000) {
            val answer = phoneMux.request(VirtualHttpRequest(method = "GET", path = "/api/v1/meta", headers = mapOf("accept" to "application/json")))
            assertEquals(responseControl.getValue("status").jsonPrimitive.int, answer.status)
            assertArrayEquals(responseBody, answer.body)

            val stream = phoneMux.openStream(VirtualStreamRequest(target = StreamTarget.EVENTS, path = "/api/v1/events"))
            val received = ByteArrayOutputStream()
            val closed = CompletableDeferred<Unit>()
            stream.onData { chunk, _ -> synchronized(received) { received.write(chunk) } }
            stream.onClose { closed.complete(Unit) }
            assertEquals(listOf(16, 16, 8), streamChunks.map { it.size })

            // The window is 16 bytes. The first 16 arrive and the host is stuck: its next send
            // waits for credit, and nothing more comes until the phone returns it.
            awaitBytes(received, 16)
            settle()
            assertEquals(listOf(16), dataRecordSizes(hostWire, hostSession.send, streamId = 3), "the host sent more than the window allows")
            stream.acknowledgeRead(16)
            awaitBytes(received, 32)
            settle()
            assertEquals(listOf(16, 16), dataRecordSizes(hostWire, hostSession.send, streamId = 3))
            stream.acknowledgeRead(16)
            awaitBytes(received, 40)
            closed.await()
            assertEquals(listOf(16, 16, 8), dataRecordSizes(hostWire, hostSession.send, streamId = 3))
            assertArrayEquals(streamChunks.reduce { acc, chunk -> acc + chunk }, received.toByteArray())
            stream.acknowledgeRead(8)

            hostMux.notifyHostSleeping(reason = "suspend", at = "2026-11-28T10:00:00.000Z")
            val notice = sleeping.await()
            assertEquals("suspend", notice.reason)
            assertEquals("2026-11-28T10:00:00.000Z", notice.at)
        }

        assertEquals(listOf("GET /api/v1/meta {accept=application/json} dev-0001", "events /api/v1/events"), seenByHost.toList())
        assertEquals(6, phoneWire.size, "the phone's records")
        assertEquals(9, hostWire.size, "the host's records")
        assertTranscript("phone", transcript.filter { it.str("from") == "phone" }.map { bytesOf(it, "wire") }, phoneWire.toList())
        assertTranscript("host", transcript.filter { it.str("from") == "host" }.map { bytesOf(it, "wire") }, hostWire.toList())

        phoneMux.close(authenticated = true)
        hostMux.close(authenticated = true)
    }

    private suspend fun awaitBytes(received: ByteArrayOutputStream, count: Int) {
        withTimeout(10_000) {
            while (synchronized(received) { received.size() } < count) delay(5)
        }
    }

    /** Long enough for anything already in flight to land: the wiring is synchronous, only the host's handler runs aside. */
    private suspend fun settle() = delay(100)

    /** The data records the host has sent on a stream so far, each by its payload size: opened with the host's own send key, from its first nonce. */
    private fun dataRecordSizes(wire: List<ByteArray>, key: NoiseCipherState, streamId: Long): List<Int> {
        val probe = key.copy().also { it.setNonce(0L) }
        return wire.map { RecordFramer.openRecord(probe, it) }
            .filter { it.kind == RecordFramer.KIND_BINARY && it.streamId == streamId }
            .map { it.payload.size }
    }

    private fun assertTranscript(side: String, expected: List<ByteArray>, actual: List<ByteArray>) {
        assertTrue(expected.isNotEmpty(), "the transcript has no $side records")
        if (expected.size != actual.size) {
            throw AssertionError("$side sent ${actual.size} records, the transcript has ${expected.size}:\n" + describe(expected, actual))
        }
        for (index in expected.indices) {
            if (!expected[index].contentEquals(actual[index])) {
                throw AssertionError("$side record $index differs from the transcript:\n" + describe(expected, actual, index))
            }
        }
    }

    private fun describe(expected: List<ByteArray>, actual: List<ByteArray>, only: Int? = null): String = buildString {
        for (index in expected.indices) {
            if (only != null && index != only) continue
            appendLine("  #$index  transcript ${expected[index].size} B ${head(expected[index])}")
            if (index < actual.size) appendLine("  #$index  here      ${actual[index].size} B ${head(actual[index])}")
        }
        if (only == null && actual.size > expected.size) {
            for (index in expected.size until actual.size) appendLine("  #$index  here only ${actual[index].size} B ${head(actual[index])}")
        }
    }

    private fun head(bytes: ByteArray): String = NoiseConformance.toHex(bytes.copyOfRange(0, minOf(bytes.size, 40)))

    private fun JsonObject.str(key: String): String = this.getValue(key).jsonPrimitive.content
}
