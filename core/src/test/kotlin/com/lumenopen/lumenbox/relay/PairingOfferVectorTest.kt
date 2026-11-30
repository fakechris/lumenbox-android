package com.lumenopen.lumenbox.relay

import com.lumenopen.lumenbox.contract.LumenBoxJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

/**
 * Links minted by the server's own `PairingOfferManager.mintOffer` and read by its own
 * `parsePairingOfferUri` (`src/mobile-relay/pairing.ts`), taken into `pairing-offer-vectors.json` by
 * `scripts/sync-pairing-vectors.sh` at the commit named in the file. The hand-written links in
 * `PairingOfferLinkTest` show what this client is meant to do with each part; these show it does it
 * with what the server writes. When the server changes the link, the script is run again and the
 * difference in the file is what has to be followed here.
 */
class PairingOfferVectorTest {
    private class Vector(val name: String, val uri: String, val mintedDirectUrls: List<String>?, val expected: JsonObject)

    private fun vectors(): List<Vector> {
        val raw = javaClass.classLoader.getResource("pairing-offer-vectors.json")!!.readText()
        val root = LumenBoxJson.default.parseToJsonElement(raw).jsonObject
        return root["vectors"]!!.jsonArray.map { element ->
            val vector = element.jsonObject
            Vector(
                name = vector["name"]!!.jsonPrimitive.content,
                uri = vector["uri"]!!.jsonPrimitive.content,
                mintedDirectUrls = vector["mint"]!!.jsonObject["directUrls"]?.let { direct -> direct.jsonArray.map { it.jsonPrimitive.content } },
                expected = vector["expected"]!!.jsonObject,
            )
        }
    }

    private fun JsonObject.string(name: String): String = this[name]!!.jsonPrimitive.content

    private fun JsonObject.stringList(name: String): List<String> = (this[name] as JsonArray).map { (it as JsonPrimitive).content }

    private fun bytes(base64Url: String): ByteArray = Base64.getUrlDecoder().decode(base64Url)

    @Test
    fun `every link the server mints reads as the server reads it`() {
        val vectors = vectors()
        assertTrue(vectors.isNotEmpty())
        for (vector in vectors) {
            val offer = try {
                ParsedPairingOffer.parse(vector.uri)
            } catch (err: NoiseRelayException) {
                throw AssertionError("${vector.name}: the link does not read (${err.code}: ${err.message})", err)
            }
            assertArrayEquals(bytes(vector.expected.string("hostPublicKey")), offer.hostPublicKey, "${vector.name}: host key")
            assertEquals(vector.expected.string("relayUrl"), offer.relayUrl, "${vector.name}: relay")
            assertEquals(vector.expected.string("routeId"), offer.routeId, "${vector.name}: route")
            assertArrayEquals(bytes(vector.expected.string("pairSecret")), offer.pairSecret, "${vector.name}: pairSecret")
            assertEquals(vector.expected.stringList("directUrls"), offer.directUrls, "${vector.name}: direct addresses")
        }
    }

    @Test
    fun `the links carry what the Mac writes, so the vectors are of the real link`() {
        for (vector in vectors()) {
            // The offer's id (8 bytes, 11 characters in base64url), a colon, the 32-byte secret.
            val secret = bytes(vector.expected.string("pairSecret"))
            assertEquals(44, secret.size, "${vector.name}: pairSecret size")
            assertEquals(11, secret.indexOf(':'.code.toByte()), "${vector.name}: the colon after the offer's id")
        }
    }

    @Test
    fun `the vectors cover each shape of the direct list`() {
        val lists = vectors().map { it.mintedDirectUrls }
        assertTrue(lists.any { it == null }, "no list")
        assertTrue(lists.any { it != null && it.size == 1 }, "one address")
        assertTrue(lists.any { it != null && it.size > 1 }, "several addresses")
        assertTrue(lists.any { list -> list?.any { !it.startsWith("ws://") && !it.startsWith("wss://") } == true }, "an address the phone drops")
        assertTrue(lists.any { list -> list?.contains("") == true }, "an empty entry")
        assertTrue(lists.any { list -> list?.any { it.contains(" ") } == true }, "an address with spaces around it")
        assertTrue(
            lists.any { list -> list?.any { it.contains("?") && it.contains("&") && it.contains("%") } == true },
            "an address with a query string of its own",
        )
    }
}
