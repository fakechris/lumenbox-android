package com.lumenopen.lumenbox.pairing

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.qrcode.QRCodeReader
import com.lumenopen.lumenbox.relay.NoiseRelayException
import com.lumenopen.lumenbox.relay.ParsedPairingOffer
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

sealed interface QrScanOutcome {
    data class ValidOffer(val rawUri: String, val offer: ParsedPairingOffer) : QrScanOutcome
    sealed interface Organisation : QrScanOutcome {
        val serverUrl: String
    }

    /** The one-time code a signed-in page shows: it signs this phone in as the person who showed it. */
    data class OrganisationOffer(override val serverUrl: String, val code: String) : Organisation {
        // The code is a credential for as long as it works: it stays out of logs.
        override fun toString(): String = "OrganisationOffer(serverUrl=$serverUrl, code=<redacted>)"
    }

    /** The server's address and nothing else: signing in is still to be done. */
    data class OrganisationDiscoveryOffer(override val serverUrl: String) : Organisation
    data class RejectedOffer(val code: String, val reason: String) : QrScanOutcome
    data class IgnoredNonLumenBox(val rawText: String) : QrScanOutcome
    data object NoQrFound : QrScanOutcome
}

/**
 * Offline Apache-2.0 QR decoder (`docs/110 §3.2`, INV-2254).
 *
 * - Decodes CameraX `ImageFormat.YUV_420_888` Y-plane luminance directly (including padded `rowStride > width`),
 *   requiring zero Google Play Services so domestic and enterprise air-gapped Android phones work identically.
 * - Tries `HybridBinarizer` first, falling back to `GlobalHistogramBinarizer` when high-density QR modules
 *   are small relative to 8x8 local block thresholds.
 * - Some valid pairing codes (2-5 % by payload, all Version 8) carry a finder-like 1:1:3:1:1 block in their data
 *   area. ZXing's single-candidate detector stops scanning once it has three consistent candidates and
 *   picks that block instead of the real bottom-left finder. `QRCodeMultiReader` tries every candidate
 *   triple, so it is the second tier; it works on camera frames, unlike `PURE_BARCODE` (INV-2302).
 * - Keeps `lumenbox://pair#...` personal pairing separate from the HTTPS-only organisation links: the sign-in code
 *   `lumenbox://pair#server=...&code=...` and the address `lumenbox://org#server=...`.
 */
object PairingQrDecoder {
    private val hints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.CHARACTER_SET to "UTF-8",
        DecodeHintType.TRY_HARDER to true,
    )

    /** A sign-in code as the server writes it: URL-safe characters, at most the contract's 200. */
    private val organisationCode = Regex("[A-Za-z0-9._~-]{1,200}")

    private fun URI.isLocalServer(): Boolean {
        val name = host?.lowercase()?.removeSuffix(".") ?: return false
        if (name.startsWith('[') && name.endsWith(']')) {
            val literal = name.substring(1, name.lastIndex).substringBefore('%')
            return ':' in literal && runCatching { InetAddress.getByName(literal).isLoopbackAddress }.getOrDefault(false)
        }
        return name == "localhost" || name.endsWith(".localhost") ||
            (name.startsWith("127.") && name.all { it.isDigit() || it == '.' })
    }

    private fun localServerError() =
        QrScanOutcome.RejectedOffer("invalid_organisation_loopback", "Local organisation address")

    fun evaluateDecodedText(
        rawText: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): QrScanOutcome {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return QrScanOutcome.NoQrFound
        val lower = trimmed.lowercase()
        val looksLikeLumenBoxPair = lower.startsWith("lumenbox://pair") ||
            lower.contains("pairsecret=") ||
            (lower.startsWith("http") && lower.contains("/pair") && lower.contains("hostpub="))
        if (!looksLikeLumenBoxPair && !lower.startsWith("lumenbox://")) {
            return QrScanOutcome.IgnoredNonLumenBox(trimmed)
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
        if (uri != null && uri.scheme.equals("lumenbox", ignoreCase = true) && uri.host.equals("org", ignoreCase = true)) {
            val fields = uri.rawFragment.orEmpty().split('&')
            val encodedServer = fields.singleOrNull()?.takeIf { it.startsWith("server=") }?.substringAfter('=')
            val origin = encodedServer?.takeIf { it.isNotBlank() }
                ?.let { runCatching { URI(URLDecoder.decode(it, StandardCharsets.UTF_8.name())) }.getOrNull() }
            if (origin?.isLocalServer() == true) return localServerError()
            if (uri.rawUserInfo == null && uri.port == -1 && uri.rawPath.isNullOrEmpty() && uri.rawQuery == null &&
                origin != null && origin.scheme.equals("https", ignoreCase = true) && origin.host != null &&
                origin.rawUserInfo == null && origin.rawQuery == null && origin.rawFragment == null &&
                (origin.rawPath.isNullOrEmpty() || origin.rawPath == "/") && (origin.port == -1 || origin.port in 1..65535)
            ) {
                return QrScanOutcome.OrganisationDiscoveryOffer(origin.toASCIIString().removeSuffix("/"))
            }
            return QrScanOutcome.RejectedOffer("invalid_organisation_discovery", "Invalid organisation server discovery QR")
        }
        if (uri != null && uri.scheme.equals("lumenbox", ignoreCase = true) && uri.host.equals("pair", ignoreCase = true)) {
            val fields = uri.rawFragment.orEmpty().split('&')
            val serverFields = fields.filter { it.startsWith("server=") }
            val codeFields = fields.filter { it.startsWith("code=") }
            if (serverFields.isNotEmpty() || codeFields.isNotEmpty()) {
                val server = serverFields.singleOrNull()?.substringAfter('=')
                val code = codeFields.singleOrNull()?.substringAfter('=')
                if (uri.rawUserInfo != null || uri.port != -1 || !uri.rawPath.isNullOrEmpty() ||
                    uri.rawQuery != null || fields.size != 2 || server.isNullOrBlank() ||
                    code == null || !organisationCode.matches(code)
                ) {
                    return QrScanOutcome.RejectedOffer("invalid_organisation_offer", "Invalid organisation pairing link")
                }
                val origin = runCatching { URI(URLDecoder.decode(server, StandardCharsets.UTF_8.name())) }.getOrNull()
                if (origin?.isLocalServer() == true) return localServerError()
                if (origin != null && origin.scheme.equals("https", ignoreCase = true) && origin.host != null &&
                    origin.rawUserInfo == null && origin.rawQuery == null && origin.rawFragment == null &&
                    origin.rawPath in listOf("", "/") && (origin.port == -1 || origin.port in 1..65535)
                ) {
                    return QrScanOutcome.OrganisationOffer(origin.toASCIIString().removeSuffix("/"), code)
                }
                return QrScanOutcome.RejectedOffer("invalid_organisation_origin", "Invalid organisation server address")
            }
        }
        return try {
            val offer = ParsedPairingOffer.parse(trimmed, nowEpochMillis)
            QrScanOutcome.ValidOffer(trimmed, offer)
        } catch (err: NoiseRelayException) {
            QrScanOutcome.RejectedOffer(err.code, err.message ?: "Invalid pairing QR")
        }
    }

    fun decodeYPlane(
        yPlane: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int = width,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): QrScanOutcome {
        if (width <= 0 || height <= 0 || rowStride < width) return QrScanOutcome.NoQrFound
        val requiredBytes = (height - 1) * rowStride + width
        if (yPlane.size < requiredBytes) return QrScanOutcome.NoQrFound

        val compactY = if (rowStride == width) {
            yPlane
        } else {
            ByteArray(width * height).also { dst ->
                for (row in 0 until height) {
                    System.arraycopy(yPlane, row * rowStride, dst, row * width, width)
                }
            }
        }

        return decode(PlanarYUVLuminanceSource(compactY, width, height, 0, 0, width, height, false), nowEpochMillis)
    }

    /** A photo's pixels, `0xAARRGGBB` row by row. */
    fun decodePixels(
        argb: IntArray,
        width: Int,
        height: Int,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): QrScanOutcome {
        if (width <= 0 || height <= 0 || argb.size < width * height) return QrScanOutcome.NoQrFound
        // A picture with no background is read as it is seen on a white page: the reader ignores how clear a pixel is.
        val seen = IntArray(width * height) { onWhite(argb[it]) }
        return decode(RGBLuminanceSource(width, height, seen), nowEpochMillis)
    }

    private fun onWhite(argb: Int): Int {
        val alpha = argb ushr 24
        if (alpha == 255) return argb
        fun channel(shift: Int) = (((argb ushr shift and 0xFF) * alpha + 255 * (255 - alpha)) / 255) shl shift
        return (0xFF shl 24) or channel(16) or channel(8) or channel(0)
    }

    private fun decode(source: LuminanceSource, nowEpochMillis: Long): QrScanOutcome {
        val reader = QRCodeReader()
        val hybrid = BinaryBitmap(HybridBinarizer(source))
        val decodedText = tryDecodeBitmap(reader, hybrid, hints)
            ?: tryDecodeAnyCandidate(hybrid)
            ?: tryDecodeBitmap(reader, BinaryBitmap(GlobalHistogramBinarizer(source)), hints)
            ?: return QrScanOutcome.NoQrFound
        return evaluateDecodedText(decodedText, nowEpochMillis)
    }

    /** Every finder-pattern triple, not just the first three that agree; a pairing code is preferred. */
    private fun tryDecodeAnyCandidate(bitmap: BinaryBitmap): String? {
        val texts = try {
            QRCodeMultiReader().decodeMultiple(bitmap, hints).map { it.text }
        } catch (_: ReaderException) {
            return null
        }
        return texts.firstOrNull { it.trim().lowercase().startsWith("lumenbox://") } ?: texts.firstOrNull()
    }

    private fun tryDecodeBitmap(
        reader: QRCodeReader,
        bitmap: BinaryBitmap,
        decodeHints: Map<DecodeHintType, Any>,
    ): String? =
        try {
            reader.decode(bitmap, decodeHints).text
        } catch (_: ReaderException) {
            null
        } finally {
            reader.reset()
        }
}
