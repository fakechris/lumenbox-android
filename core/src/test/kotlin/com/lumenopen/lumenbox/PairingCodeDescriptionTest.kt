package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.conformance.NoiseConformance
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.PairingCodeDescription
import com.lumenopen.lumenbox.pairing.PairingCodeAnswer
import com.lumenopen.lumenbox.pairing.PairingQrDecoder
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import com.lumenopen.lumenbox.relay.NoiseRelayException
import com.lumenopen.lumenbox.relay.NoiseSymmetricState
import com.lumenopen.lumenbox.relay.ParsedPairingOffer
import com.lumenopen.lumenbox.relay.RelayWebSocket
import com.lumenopen.lumenbox.relay.WebSocketRelayConnector
import com.lumenopen.lumenbox.relay.X25519Curve
import com.lumenopen.lumenbox.relay.X25519Keypair
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Asking what a scanned code is: an organisation's server over HTTPS, a personal Mac inside the pairing channel. */
class PairingCodeDescriptionTest {
    private val requests = mutableListOf<TransportRequest>()

    private fun server(
        capabilities: String = "\"describePairingCode\"",
        installation: String = """{"mode":"organisation","name":"Acme Studio"}""",
        answer: TransportResponse = ok("""{"status":"unknown"}"""),
    ) = PkceOAuthClient(unauthenticatedRoundTrip = { origin, request ->
        assertEquals("https://org.example:8443", origin)
        requests += request
        when (request.path) {
            "/api/v1/meta" -> ok("""{"api":"1.36","server":"0.6.0","installation":$installation,"capabilities":[$capabilities],"preview":[]}""")
            "/api/v1/auth/pair/describe" -> answer
            else -> error("Asking what a code is asks nothing else: ${request.path}")
        }
    })

    private fun ok(body: String) = TransportResponse(200, body = body.toByteArray())

    private suspend fun PkceOAuthClient.ask() = describePairingCode("https://org.example:8443/", "fixture-code")

    @Test
    fun `a server names the organisation, the account and the time left`() = runTest {
        val answer = server(
            answer = ok(
                """{"status":"ready","installation":{"mode":"organisation","id":"i","name":"Acme Studio"},
                   "account":{"name":"Lin Xia"},"expiresInSeconds":97,"expiresAt":"2027-01-01T00:02:00Z","later":1}""",
            ),
        ).ask()
        assertEquals(PairingCodeAnswer.Works("Acme Studio", "Lin Xia", 97), answer)
        val asked = requests.last()
        assertEquals("POST", asked.method)
        assertEquals("""{"code":"fixture-code"}""", String(asked.body!!))
        assertNull(asked.idempotencyKey)
    }

    @Test
    fun `a code that is over names nothing, whatever came with it`() = runTest {
        for ((status, expected) in listOf(
            "expired" to PairingCodeAnswer.Expired,
            "used" to PairingCodeAnswer.Used,
            "unknown" to PairingCodeAnswer.Unknown,
            "paused" to PairingCodeAnswer.Unknown,
        )) {
            assertEquals(expected, server(answer = ok("""{"status":"$status","account":{"name":"Lin Xia"}}""")).ask())
        }
    }

    @Test
    fun `an older server is not asked, and only names itself`() = runTest {
        assertEquals(PairingCodeAnswer.Works("Acme Studio", null, null), server(capabilities = "").ask())
        assertEquals(PairingCodeAnswer.NOT_SAID, server(capabilities = "", installation = """{"mode":"organisation"}""").ask())
        assertTrue(requests.all { it.path == "/api/v1/meta" })
    }

    @Test
    fun `no code is sent to a server that is no organisation's, and a refusal is not an answer`() = runTest {
        for (mode in listOf("single-machine", "something-new")) {
            val error = runCatching { server(installation = """{"mode":"$mode"}""").ask() }.exceptionOrNull()
            assertTrue(error is OrganisationAuthException, mode)
        }
        assertTrue(requests.all { it.path == "/api/v1/meta" })
        val limited = server(answer = TransportResponse(429, body = """{"code":"sign-in-limited","error":"-"}""".toByteArray()))
        assertTrue(runCatching { limited.ask() }.exceptionOrNull() is ApiEnvelopeException)
    }

    // A personal Mac.

    private val mac = X25519Keypair.generate()
    private val secret = "offer_1:".toByteArray() + ByteArray(32) { 7 }
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val offer = ParsedPairingOffer.parse(
        "lumenbox://pair#hostPub=${encoder.encodeToString(mac.publicKey)}&relay=wss%3A%2F%2Frelay.example.net&route=rt" +
            "&pairSecret=${encoder.encodeToString(secret)}&direct=ws%3A%2F%2F10.0.0.1%3A1%2Fws",
    )

    /** The Mac's end of one socket; [reply] null refuses, as a Mac from before codes were described does. */
    private inner class MacSocket(private val reply: String?, private val closeCode: Int = 4003) : RelayWebSocket {
        private var text: (String) -> Unit = {}
        private var closed: (Int, String) -> Unit = { _, _ -> }
        var asked: String? = null

        override fun sendText(text: String) {
            val envelope = LumenBoxJson.default.parseToJsonElement(text).jsonObject
            if (envelope["type"]?.jsonPrimitive?.contentOrNull == "client_connect") return this.text("""{"type":"client_connected"}""")
            val message = Base64.getUrlDecoder().decode(envelope.getValue("message").jsonPrimitive.content)
            val noise = NoiseSymmetricState("Noise_NK_25519_ChaChaPoly_SHA256")
            noise.mixHash("lumenbox-relay/1".toByteArray())
            noise.mixHash(mac.publicKey)
            val phone = message.copyOfRange(0, 32)
            noise.mixHash(phone)
            noise.mixKey(X25519Curve.diffieHellman(mac.privateKey, phone))
            asked = String(noise.decryptAndHash(message.copyOfRange(32, message.size)))
            if (reply == null) return closed(closeCode, "Rejected by host")
            val own = X25519Keypair.generate()
            noise.mixHash(own.publicKey)
            noise.mixKey(X25519Curve.diffieHellman(own.privateKey, phone))
            val ready = buildJsonObject {
                put("type", "pair_ready")
                put("message", encoder.encodeToString(own.publicKey + noise.encryptAndHash(reply.toByteArray())))
            }
            this.text(ready.toString())
        }

        override fun sendBinary(bytes: ByteArray) = error("No session follows the question")
        override fun onText(listener: (String) -> Unit) { text = listener }
        override fun onBinary(listener: (ByteArray) -> Unit) = Unit
        override fun onClose(listener: (code: Int, reason: String) -> Unit) { closed = listener }
        override fun close(code: Int, reason: String) = Unit
    }

    private fun connector(socket: RelayWebSocket, direct: Boolean) = WebSocketRelayConnector(socketFactory = { url, _ ->
        if (url.startsWith("ws://") && !direct) error("Not on this network")
        socket
    })

    @Test
    fun `a Mac says its name and the time left, near it and through the relay`() = runTest {
        for (direct in listOf(true, false)) {
            val socket = MacSocket("""{"status":"ready","installation":{"mode":"single-machine","name":"Studio Mac"},"account":{"name":"Ana"},"expiresInSeconds":97}""")
            val said = connector(socket, direct).describeOffer(offer)!!
            assertEquals(PairingCodeAnswer.Works("Studio Mac", "Ana", 97), PairingCodeAnswer.of(said))
            // The question carries no key, no name and nothing else of this phone's.
            assertEquals("""{"describe":true,"pairSecret":"${encoder.encodeToString(secret)}"}""", socket.asked)
        }
    }

    @Test
    fun `an older Mac refuses the question, and is then unnamed`() = runTest {
        for (direct in listOf(true, false)) assertNull(connector(MacSocket(null), direct).describeOffer(offer))
        val lost = runCatching { connector(MacSocket(null, closeCode = 1006), true).describeOffer(offer) }.exceptionOrNull()
        assertEquals("pair_closed", (lost as NoiseRelayException).code)
    }

    /** The handshakes the server's own tests hold (`docs/contracts/client-api`): one for each answer a Mac gives. */
    @Test
    fun `the server's own exchanges replay byte for byte, and say the four answers`() {
        val json = javaClass.classLoader.getResource("pairing-code-vectors.json")!!.readText()
        assertEquals(mapOf(NoiseConformance.NK to 4), NoiseConformance.packageHandshakes(json, setOf(NoiseConformance.NK)))
        val said = LumenBoxJson.default.parseToJsonElement(json).jsonObject.getValue("vectors").jsonArray.map { vector ->
            val payload = vector.jsonObject.getValue("messages").jsonArray[1].jsonObject.getValue("payload").jsonPrimitive.content
            val text = String(payload.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            PairingCodeAnswer.of(LumenBoxJson.default.decodeFromString(PairingCodeDescription.serializer(), text))
        }
        assertTrue(said.first() is PairingCodeAnswer.Works)
        assertEquals(setOf(PairingCodeAnswer.Expired, PairingCodeAnswer.Used, PairingCodeAnswer.Unknown), said.drop(1).toSet())
    }

    @Test
    fun `a code in a photo is read`() {
        val text = "lumenbox://pair#server=https%3A%2F%2Fbox.example.com&code=abc"
        val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 240, 240)
        val width = 400
        val height = 300
        val photo = IntArray(width * height) { at ->
            val x = at % width - 80
            val y = at / width - 30
            if (x in 0 until 240 && y in 0 until 240 && code[x, y]) 0xFF202020.toInt() else 0xFFF0EEE8.toInt()
        }
        assertEquals(QrScanOutcome.OrganisationOffer("https://box.example.com", "abc"), PairingQrDecoder.decodePixels(photo, width, height))
        // Saved with no background: a clear pixel is black underneath.
        val clear = photo.map { if (it == 0xFF202020.toInt()) it else 0 }.toIntArray()
        assertEquals(QrScanOutcome.OrganisationOffer("https://box.example.com", "abc"), PairingQrDecoder.decodePixels(clear, width, height))
        assertEquals(QrScanOutcome.NoQrFound, PairingQrDecoder.decodePixels(IntArray(100 * 100) { -1 }, 100, 100))
        assertFalse(PairingQrDecoder.decodePixels(photo, 1_000, 1_000) is QrScanOutcome.OrganisationOffer)
    }
}
