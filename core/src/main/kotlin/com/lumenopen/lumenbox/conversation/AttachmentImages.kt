package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.Attachment
import com.lumenopen.lumenbox.relay.NoiseRelayException
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

sealed interface AttachmentImage {
    data class Available(val bytes: ByteArray, val sha256: String? = null) : AttachmentImage
    data object Revalidated : AttachmentImage
    data object Missing : AttachmentImage
    data object Denied : AttachmentImage
    data object SignInRequired : AttachmentImage
    data object Retryable : AttachmentImage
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
    cachedSha256: String? = null,
): AttachmentImage = withContext(Dispatchers.IO) {
    val id = attachment.attachmentId?.takeIf { it.isNotBlank() }
    if (id == null || attachment.unavailable) return@withContext AttachmentImage.Missing
    if (AttachmentMediaKind.infer(attachment.kind, attachment.mimeType) != AttachmentMediaKind.IMAGE) {
        return@withContext AttachmentImage.Unavailable
    }
    val transport = transportProvider() ?: return@withContext AttachmentImage.Retryable
    val path = "/api/v1/attachments/" + URLEncoder.encode(id, StandardCharsets.UTF_8.name()).replace("+", "%20")
    val metadata = transport.sendForImage(TransportRequest("GET", path, mapOf("Accept" to "application/json")))
    if (metadata == null) return@withContext AttachmentImage.Retryable
    if (metadata.statusCode != 200) return@withContext metadata.imageFailure()
    val ticket = LumenBoxJson.default.decodeFromString(Attachment.serializer(), metadata.body.toString(Charsets.UTF_8))
    if (ticket.id != id || ticket.conversationId != conversationId ||
        !ticket.mimeType.startsWith("image/", ignoreCase = true) || ticket.sizeBytes !in 1..MAX_ATTACHMENT_BYTES ||
        !ticket.hasValidContentLink(path)
    ) return@withContext AttachmentImage.Unavailable

    if (ticket.sha256 == cachedSha256) return@withContext AttachmentImage.Revalidated
    val content = transport.sendForImage(TransportRequest("GET", ticket.url, mapOf("Accept" to "image/*")))
    if (content == null) return@withContext AttachmentImage.Retryable
    if (content.statusCode != 200) return@withContext content.imageFailure()
    if (content.body.size.toLong() != ticket.sizeBytes) return@withContext AttachmentImage.Unavailable

    val actual = attachmentDigest(content.body)
    if (actual == ticket.sha256) AttachmentImage.Available(content.body, actual) else AttachmentImage.Unavailable
}

internal fun Attachment.hasValidContentLink(path: String): Boolean =
    url.substringBefore('?') == "$path/content" && linkQuery.matches(url.substringAfter('?', "")) &&
        sha256Hex.matches(sha256)

internal fun attachmentDigest(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    return buildString(64) {
        for (byte in digest) {
            append(HEX_DIGITS[(byte.toInt() ushr 4) and 15])
            append(HEX_DIGITS[byte.toInt() and 15])
        }
    }
}

private suspend fun ApiTransport.sendForImage(request: TransportRequest): TransportResponse? =
    try {
        send(request)
    } catch (_: IOException) {
        null
    } catch (_: NoiseRelayException) {
        null
    } catch (err: OrganisationAuthException) {
        when (err.problem) {
            AuthProblem.MISSING_REFRESH_TOKEN, AuthProblem.REFRESH_DENIED_HTTP ->
                TransportResponse(401)
            AuthProblem.REFRESH_FAILED_HTTP -> err.httpStatus?.let { TransportResponse(it) }
            else -> throw err
        }
    }

private fun TransportResponse.imageFailure(): AttachmentImage =
    attachmentImageFailure(statusCode, ApiErrorEnvelope.inBody(body)?.code)

fun attachmentImageFailure(statusCode: Int, code: String?): AttachmentImage {
    return when {
        statusCode == 404 && code == "attachment-missing" -> AttachmentImage.Missing
        statusCode == 401 && code != "access-removed" -> AttachmentImage.SignInRequired
        statusCode in listOf(401, 403, 404, 410) -> AttachmentImage.Denied
        statusCode == 408 || statusCode == 429 || statusCode in 500..599 -> AttachmentImage.Retryable
        else -> AttachmentImage.Unavailable
    }
}
