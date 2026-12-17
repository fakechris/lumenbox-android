package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.Attachment
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

sealed interface AttachmentImage {
    data class Available(val bytes: ByteArray) : AttachmentImage
    data object Missing : AttachmentImage
    data object Unavailable : AttachmentImage
}

private const val MAX_ATTACHMENT_BYTES = 25L * 1024 * 1024
private val linkQuery = Regex("link=[A-Za-z0-9_-]+")
private val sha256Hex = Regex("[0-9a-f]{64}")
private const val HEX_DIGITS = "0123456789abcdef"

internal suspend fun fetchAttachmentImage(
    transportProvider: () -> ApiTransport?,
    conversationId: String,
    attachment: AttachmentSummary,
): AttachmentImage = withContext(Dispatchers.IO) {
    val id = attachment.attachmentId?.takeIf { it.isNotBlank() }
    if (id == null || attachment.unavailable) return@withContext AttachmentImage.Missing
    if (AttachmentMediaKind.infer(attachment.kind, attachment.mimeType) != AttachmentMediaKind.IMAGE) {
        return@withContext AttachmentImage.Unavailable
    }
    val transport = transportProvider() ?: return@withContext AttachmentImage.Unavailable
    val path = "/api/v1/attachments/" + URLEncoder.encode(id, StandardCharsets.UTF_8.name()).replace("+", "%20")
    val metadata = transport.send(TransportRequest("GET", path, mapOf("Accept" to "application/json")))
    if (metadata.statusCode != 200) return@withContext metadata.imageFailure()
    val ticket = LumenBoxJson.default.decodeFromString(Attachment.serializer(), metadata.body.toString(Charsets.UTF_8))
    if (ticket.id != id || ticket.conversationId != conversationId ||
        !ticket.mimeType.startsWith("image/", ignoreCase = true) || ticket.sizeBytes !in 1..MAX_ATTACHMENT_BYTES ||
        !sha256Hex.matches(ticket.sha256)
    ) return@withContext AttachmentImage.Unavailable

    val contentPath = "$path/content"
    if (ticket.url.substringBefore('?') != contentPath || !linkQuery.matches(ticket.url.substringAfter('?', ""))) {
        return@withContext AttachmentImage.Unavailable
    }
    val content = transport.send(TransportRequest("GET", ticket.url, mapOf("Accept" to "image/*")))
    if (content.statusCode != 200) return@withContext content.imageFailure()
    if (content.body.size.toLong() != ticket.sizeBytes) return@withContext AttachmentImage.Unavailable

    val digest = MessageDigest.getInstance("SHA-256").digest(content.body)
    val actual = buildString(64) {
        for (byte in digest) {
            append(HEX_DIGITS[(byte.toInt() ushr 4) and 15])
            append(HEX_DIGITS[byte.toInt() and 15])
        }
    }
    if (actual == ticket.sha256) AttachmentImage.Available(content.body) else AttachmentImage.Unavailable
}

private fun TransportResponse.imageFailure(): AttachmentImage =
    if (statusCode == 404 && ApiErrorEnvelope.inBody(body)?.code == "attachment-missing") {
        AttachmentImage.Missing
    } else {
        AttachmentImage.Unavailable
    }
