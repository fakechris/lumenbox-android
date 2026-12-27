package com.lumenopen.lumenbox.app.health

import android.content.Context
import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

internal enum class Event { LOGIN, FIRST_REPLY, NOTIFICATION, SHARE }

internal enum class End(val outcome: String) {
    SUCCESS("success"),
    NETWORK("failure"), AUTH("failure"), INVALID("failure"), TIMEOUT("failure"),
    UNAVAILABLE("failure"), OTHER("failure"),
    CANCELLED("interrupted"), ABANDONED("interrupted");

    val code get() = if (this == SUCCESS) "none" else name.lowercase()
}

internal fun Throwable.journeyEnd(): End = when (this) {
    is SocketTimeoutException, is TimeoutCancellationException -> End.TIMEOUT
    is CancellationException -> End.CANCELLED
    is IOException -> End.NETWORK
    is OrganisationAuthException -> when (problem) {
        AuthProblem.PKCE_EXPIRED -> End.TIMEOUT
        AuthProblem.OAUTH_DENIED -> End.CANCELLED
        AuthProblem.NO_OAUTH_PROVIDERS -> End.UNAVAILABLE
        AuthProblem.EMPTY_SERVER_ADDRESS, AuthProblem.MALFORMED_SERVER_ADDRESS,
        AuthProblem.NOT_ORGANISATION_SERVER, AuthProblem.INVALID_OAUTH_CALLBACK -> End.INVALID
        else -> End.AUTH
    }
    is IllegalArgumentException -> End.INVALID
    is ApiEnvelopeException -> when (statusCode) {
        401, 403 -> End.AUTH
        408, 504 -> End.TIMEOUT
        400, 422 -> End.INVALID
        429, in 500..599 -> End.UNAVAILABLE
        else -> End.OTHER
    }
    else -> End.OTHER
}

internal fun duration(ms: Long) = when {
    ms < 1_000 -> "lt1s"
    ms < 5_000 -> "1to5s"
    ms < 30_000 -> "5to30s"
    ms < 120_000 -> "30to120s"
    else -> "ge120s"
}

@Serializable
internal data class Journey(
    val version: String,
    val build: String,
    val osMajor: Int,
    val channel: String,
    val event: String,
    val id: String = UUID.randomUUID().toString(),
    val schema: Int = 1,
    val platform: String = "android",
    val outcome: String = "started",
    val duration: String = "none",
    val code: String = "none",
) : Upload {
    fun end(result: End, elapsed: Long) = copy(
        outcome = result.outcome,
        duration = duration(elapsed),
        code = result.code,
    )

    fun payload(): String {
        validateBuild(schema, platform, version, build, osMajor, id)
        require(channel == "gms" || channel == "standard" && event != "notification")
        require(Event.entries.any { it.name.lowercase() == event })
        if (outcome == "started") {
            require(duration == "none" && code == "none")
        } else {
            require(duration in setOf("lt1s", "1to5s", "5to30s", "30to120s", "ge120s"))
            require(End.entries.any { it.outcome == outcome && it.code == code })
        }
        return codec.encodeToString(this)
    }
}

@Serializable
internal data class Active(val start: Journey, val elapsedRealtime: Long, val shared: Boolean)

@Serializable
internal data class Journal(
    val active: List<Active> = emptyList(),
    val last: Journey? = null,
    val queue: List<Journey> = emptyList(),
) {
    fun localOnly() = copy(active = active.map { it.copy(shared = false) }, queue = emptyList())

    fun begin(build: HealthRecord, event: Event, now: Long, share: Boolean): Journal {
        if (build.channel !in setOf("standard", "gms") ||
            event == Event.NOTIFICATION && build.channel != "gms" || active.size >= 16
        ) return this
        val row = Journey(build.version, build.build, build.osMajor, build.channel, event.name.lowercase())
        return copy(active = active + Active(row, now, share), queue = append(row, share))
    }

    fun finish(id: String, end: End, now: Long): Journal {
        val attempt = active.find { it.start.id == id } ?: return this
        val row = attempt.start.end(end, now - attempt.elapsedRealtime)
        return copy(active = active - attempt, last = row, queue = append(row, attempt.shared))
    }

    private fun append(row: Journey, share: Boolean): List<Journey> {
        if (!share) return queue
        if (queue.size < 64) return queue + row
        // Evict a whole completed attempt, never half of a queued pair.
        val oldest = queue.first { it.outcome != "started" }
        return queue.filterNot { it.id == oldest.id } + row
    }
}

internal class Attempt(private val store: HealthStore, val id: String) {
    fun staged(key: String) {
        runCatching { store.trackShare(key, id) }
    }

    fun finish(end: End) {
        runCatching { store.finishJourney(id, end) }
    }
}

internal fun Context.startJourney(event: Event): Attempt? = runCatching {
    (applicationContext as? HealthApplication)?.health?.startJourney(event)
}.getOrNull()
