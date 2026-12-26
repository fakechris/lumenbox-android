package com.lumenopen.lumenbox.app.health

import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json

internal enum class Exit { CRASH, ANR, NORMAL, UNKNOWN }

internal fun channel(buildType: String) = when (buildType) {
    "release" -> "standard"
    "gmsRelease" -> "gms"
    else -> "dev"
}

internal fun stackHash(frames: Array<StackTraceElement>): String? {
    val names = frames.asSequence()
        .filter { it.className.startsWith("com.lumenopen.lumenbox.") }
        .take(32)
        .joinToString("\n") { it.className + "#" + it.methodName }
    if (names.isEmpty()) return null
    return MessageDigest.getInstance("SHA-256").digest(names.toByteArray())
        .joinToString("") { "%02x".format(it) }
}

@Serializable
internal data class HealthRecord(
    val version: String,
    val build: String,
    val osMajor: Int,
    val channel: String,
    val id: String = UUID.randomUUID().toString(),
    val schema: Int = 1,
    val platform: String = "android",
    val startup: String = "unknown",
    val session: String = "unknown",
    val anr: Boolean? = null,
    val safeMode: Boolean = false,
    val stackHash: String? = null,
) {
    fun terminal(exit: Exit): HealthRecord {
        val crash = session == "crash" || exit == Exit.CRASH
        val failed = crash || exit == Exit.ANR
        return copy(
            startup = if (startup == "pending" && failed) "failed" else if (startup == "pending") "unknown" else startup,
            session = when {
                crash -> "crash"
                exit == Exit.NORMAL || exit == Exit.ANR -> "clean"
                else -> "unknown"
            },
            anr = when (exit) {
                Exit.ANR -> true
                Exit.UNKNOWN -> null
                else -> false
            },
        )
    }

    fun payload(): String {
        validateBuild(schema, platform, version, build, osMajor, id)
        require(channel in setOf("standard", "gms", "dev"))
        require(startup in setOf("ready", "failed", "unknown") && session in setOf("clean", "crash", "unknown"))
        require(stackHash == null || stackHash.matches(Regex("[0-9a-f]{64}")))
        val fields = codec.encodeToJsonElement(serializer(), this) as JsonObject
        return JsonObject(if (stackHash == null) fields - "stackHash" else fields).toString()
    }
}

internal val codec = Json { encodeDefaults = true }

internal fun validateBuild(schema: Int, platform: String, version: String, build: String, osMajor: Int, id: String) {
    require(schema == 1 && platform == "android")
    require(version.matches(Regex("[0-9]{1,6}(\\.[0-9]{1,6}){0,3}")))
    require(build.matches(Regex("[0-9]{1,20}")) && osMajor in 1..999)
    require(UUID.fromString(id).let { it.version() == 4 && it.variant() == 2 && it.toString() == id })
}
