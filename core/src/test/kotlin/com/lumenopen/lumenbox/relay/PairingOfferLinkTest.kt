package com.lumenopen.lumenbox.relay

import com.lumenopen.lumenbox.pairing.PairingQrDecoder
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

/**
 * The pairing link as the Mac writes it (`mintOffer`, `src/mobile-relay/pairing.ts`): `pairSecret` carries
 * the offer's id before the secret, and `URLSearchParams` joins the direct addresses with commas, encoding
 * each comma as `%2C`.
 */
class PairingOfferLinkTest {
    private val b64Encoder = Base64.getUrlEncoder().withoutPadding()
    private val hostPublicKey = X25519Keypair.fromPrivateSeed(ByteArray(32) { (it + 1).toByte() }).publicKey
    private val bareSecret = ByteArray(32) { (0x10 + it).toByte() }

    /** What `mintOffer` writes: the offer's id (8 random bytes, base64url), a colon, the 32-byte secret. */
    private fun macPairSecret(
        offerId: ByteArray = ByteArray(8) { (0x50 + it).toByte() },
        secret: ByteArray = bareSecret,
    ): ByteArray = b64Encoder.encodeToString(offerId).toByteArray(Charsets.UTF_8) + ':'.code.toByte() + secret

    /** The link's fixed part, built the way `URLSearchParams.toString()` writes it. */
    private fun link(pairSecret: ByteArray = bareSecret, direct: String? = null): String {
        val fragment = StringBuilder("lumenbox://pair#")
            .append("hostPub=").append(b64Encoder.encodeToString(hostPublicKey))
            .append("&relay=wss%3A%2F%2Frelay.example.net%2Fv1")
            .append("&route=rt_1")
            .append("&pairSecret=").append(b64Encoder.encodeToString(pairSecret))
        if (direct != null) fragment.append("&direct=").append(direct)
        return fragment.toString()
    }

    @Test
    fun `a secret with the offer's id before it is taken whole, as the Mac writes it`() {
        val secretWithId = macPairSecret()

        assertEquals(44, secretWithId.size)
        val offer = ParsedPairingOffer.parse(link(pairSecret = secretWithId))
        assertArrayEquals(secretWithId, offer.pairSecret)
        // A bare secret, from a Mac that named no offer, is still taken.
        assertArrayEquals(bareSecret, ParsedPairingOffer.parse(link(pairSecret = bareSecret)).pairSecret)
    }

    @Test
    fun `a scanned link the Mac minted is a valid offer`() {
        val outcome = PairingQrDecoder.evaluateDecodedText(link(pairSecret = macPairSecret()))

        assertTrue(outcome is QrScanOutcome.ValidOffer)
    }

    @Test
    fun `a secret that is neither 32 bytes nor an offer id and 32 bytes is refused`() {
        val refused = listOf(
            macPairSecret(secret = ByteArray(31) { (0x10 + it).toByte() }),
            macPairSecret(secret = ByteArray(33) { (0x10 + it).toByte() }),
            byteArrayOf(':'.code.toByte()) + bareSecret,
            "ab:cd:".toByteArray() + bareSecret,
            ByteArray(31) { 1 },
            ByteArray(44) { (it + 1).toByte() },
        )

        for (secret in refused) {
            val error = assertThrows(NoiseRelayException::class.java) { ParsedPairingOffer.parse(link(pairSecret = secret)) }
            assertEquals("invalid_pairing_uri", error.code)
        }
        assertTrue(PairingQrDecoder.evaluateDecodedText(link(pairSecret = refused.first())) is QrScanOutcome.RejectedOffer)
    }

    @Test
    fun `direct addresses joined with commas are separate addresses`() {
        val offer = ParsedPairingOffer.parse(
            link(direct = "ws%3A%2F%2Fstudio-mac.local%3A8412%2Fdirect%2Cwss%3A%2F%2Fmac.example.net%2Fdirect"),
        )

        assertEquals(
            listOf("ws://studio-mac.local:8412/direct", "wss://mac.example.net/direct"),
            offer.directUrls,
        )
    }

    @Test
    fun `a scanned link yields an offer whose direct addresses are separate`() {
        val outcome = PairingQrDecoder.evaluateDecodedText(
            link(direct = "ws%3A%2F%2Fstudio-mac.local%3A8412%2Fdirect%2Cws%3A%2F%2Fmac.example.net%3A8412%2Fdirect"),
        )

        val offer = (outcome as QrScanOutcome.ValidOffer).offer
        assertEquals(2, offer.directUrls.size)
    }

    @Test
    fun `direct entries that are blank or not sockets are dropped, whatever the case of the scheme`() {
        val offer = ParsedPairingOffer.parse(
            link(
                direct = "ws%3A%2F%2Fstudio-mac.local%3A8412%2Fdirect%2C+%2Chttps%3A%2F%2Fmac.example.net%2F" +
                    "%2C+WSS%3A%2F%2Fmac.example.net%2Fdirect+%2C%2C"
            ),
        )

        assertEquals(
            listOf("ws://studio-mac.local:8412/direct", "WSS://mac.example.net/direct"),
            offer.directUrls,
        )
    }

    @Test
    fun `a link without direct addresses, or with an empty list, has none`() {
        assertTrue(ParsedPairingOffer.parse(link()).directUrls.isEmpty())
        assertTrue(ParsedPairingOffer.parse(link(direct = "")).directUrls.isEmpty())
        assertTrue(ParsedPairingOffer.parse(link(direct = "%2C%2C")).directUrls.isEmpty())
    }
}
