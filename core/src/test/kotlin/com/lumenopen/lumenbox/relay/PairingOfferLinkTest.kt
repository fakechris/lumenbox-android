package com.lumenopen.lumenbox.relay

import com.lumenopen.lumenbox.pairing.PairingQrDecoder
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

/**
 * The pairing link as the Mac writes it (`mintOffer`, `src/mobile-relay/pairing.ts`): `URLSearchParams`
 * joins the direct addresses with commas and encodes each comma as `%2C`.
 */
class PairingOfferLinkTest {
    private val b64Encoder = Base64.getUrlEncoder().withoutPadding()
    private val hostPublicKey = X25519Keypair.fromPrivateSeed(ByteArray(32) { (it + 1).toByte() }).publicKey

    /** The link's fixed part, built the way `URLSearchParams.toString()` writes it. */
    private fun link(direct: String? = null): String {
        val fragment = StringBuilder("lumenbox://pair#")
            .append("hostPub=").append(b64Encoder.encodeToString(hostPublicKey))
            .append("&relay=wss%3A%2F%2Frelay.example.net%2Fv1")
            .append("&route=rt_1")
            .append("&pairSecret=").append(b64Encoder.encodeToString(ByteArray(32) { (0x10 + it).toByte() }))
        if (direct != null) fragment.append("&direct=").append(direct)
        return fragment.toString()
    }

    @Test
    fun `direct addresses joined with commas are separate addresses`() {
        val offer = ParsedPairingOffer.parse(
            link("ws%3A%2F%2Fstudio-mac.local%3A8412%2Fdirect%2Cwss%3A%2F%2Fmac.example.net%2Fdirect"),
        )

        assertEquals(
            listOf("ws://studio-mac.local:8412/direct", "wss://mac.example.net/direct"),
            offer.directUrls,
        )
    }

    @Test
    fun `a scanned link yields an offer whose direct addresses are separate`() {
        val outcome = PairingQrDecoder.evaluateDecodedText(
            link("ws%3A%2F%2Fstudio-mac.local%3A8412%2Fdirect%2Cws%3A%2F%2Fmac.example.net%3A8412%2Fdirect"),
        )

        val offer = (outcome as QrScanOutcome.ValidOffer).offer
        assertEquals(2, offer.directUrls.size)
    }

    @Test
    fun `direct entries that are blank or not sockets are dropped, whatever the case of the scheme`() {
        val offer = ParsedPairingOffer.parse(
            link(
                "ws%3A%2F%2Fstudio-mac.local%3A8412%2Fdirect%2C+%2Chttps%3A%2F%2Fmac.example.net%2F" +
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
        assertTrue(ParsedPairingOffer.parse(link("")).directUrls.isEmpty())
        assertTrue(ParsedPairingOffer.parse(link("%2C%2C")).directUrls.isEmpty())
    }
}
