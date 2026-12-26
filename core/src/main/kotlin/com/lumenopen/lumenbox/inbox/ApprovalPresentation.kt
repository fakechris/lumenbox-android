package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.contract.InboxDecisionItem.ToolApproval
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.OffsetDateTime

data class CreatedAgent(val name: String, val role: String?)

// Only summarize a complete host-generated CreateAgent request. Extra arguments, truncated
// descriptions and ambiguous JSON must remain visible in full before consent.
fun ToolApproval.createdAgent(): CreatedAgent? {
    if (wire.approval?.action != "create a new agent with its own tools") return null
    val prefix = "${agentName ?: return null}: CreateAgent — "
    if (!description.startsWith(prefix)) return null
    val raw = description.removePrefix(prefix)
    val args = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
    if (args.toString() != raw || args.keys.any { it != "name" && it != "role" }) return null
    fun text(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val name = text("name")?.takeIf { it.isNotBlank() } ?: return null
    if ("role" in args && text("role") == null) return null
    return CreatedAgent(name, text("role"))
}

fun ToolApproval.expiresWithoutAction(): Boolean {
    val at = wire.ifIgnored?.removePrefix("With no answer it expires at ")?.removeSuffix("; nothing is done.") ?: return false
    if (wire.ifIgnored != "With no answer it expires at $at; nothing is done.") return false
    val expires = runCatching { OffsetDateTime.parse(at.replace(' ', 'T')).toInstant() }.getOrNull() ?: return false
    return wire.deadline?.toInstant()?.truncatedTo(java.time.temporal.ChronoUnit.MINUTES) == expires
}
