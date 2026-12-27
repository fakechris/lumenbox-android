package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val MAX_EXPORT_MESSAGES = 50

@Serializable
data class ExportMessage(val id: String, val kind: String, val text: String)

@Serializable
private data class ExportSelection(val messageIds: List<String>)

@Serializable
private data class ExportResponse(val items: List<ExportMessage>)

class ExportAccessDenied : Exception()
class ExportChanged : Exception()

/** Both reads use the live installation. Never enqueue, cache, or substitute timeline text. */
internal suspend fun ApiTransport.readMessageExport(path: String, ids: List<String>): List<ExportMessage> {
    require(ids.size in 1..MAX_EXPORT_MESSAGES && ids.toSet().size == ids.size)
    require(ids.all { it.startsWith("m_") && it.length > 2 })
    val response = send(
        TransportRequest(
            method = "POST",
            idempotencyKey = null,
            path = path,
            headers = mapOf("Content-Type" to "application/json", "Cache-Control" to "no-store, no-cache"),
            body = Json.encodeToString(ExportSelection.serializer(), ExportSelection(ids)).toByteArray(),
        )
    )
    if (response.statusCode in listOf(401, 403, 404)) throw ExportAccessDenied()
    check(response.statusCode == 200)
    val items = Json.decodeFromString(ExportResponse.serializer(), response.body.decodeToString(throwOnInvalidSequence = true)).items
    check(items.size == ids.size && items.map { it.id }.toSet() == ids.toSet())
    check(items.all { it.kind in setOf("person", "agent") && it.text.isNotBlank() })
    return items
}

class MessageExport internal constructor(
    val items: List<ExportMessage>,
    private val reload: suspend () -> List<ExportMessage>,
) {
    suspend fun confirm() {
        if (reload() != items) throw ExportChanged()
    }
}
