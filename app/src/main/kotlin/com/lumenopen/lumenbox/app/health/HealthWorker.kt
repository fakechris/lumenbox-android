package com.lumenopen.lumenbox.app.health

import android.content.Context
import android.content.RestrictionsManager
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

internal sealed interface Upload

@Serializable
internal data class Pending(val record: HealthRecord, val attempts: Int = 0) : Upload

internal class Destination(val origin: String, val token: String) {
    override fun equals(other: Any?) = other is Destination && origin == other.origin && token == other.token
    override fun hashCode() = origin.hashCode()
}

internal data class Policy(val enabled: Boolean, val destination: Destination?) {
    fun effective(localEnabled: Boolean, consentOrigin: String?): Policy {
        val collect = enabled && localEnabled
        return Policy(collect, destination?.takeIf { collect && it.origin == consentOrigin })
    }
}

internal data class HealthSettings(
    val allowed: Boolean,
    val enabled: Boolean,
    val origin: String?,
    val sharing: Boolean,
    val tracing: Boolean = false,
)

internal fun destination(origin: String?, token: String?): Destination? {
    if (origin == null || token == null || !token.matches(Regex("[A-Za-z0-9._~+/-]{1,1024}=*"))) return null
    val uri = runCatching { URI(origin) }.getOrNull() ?: return null
    if (uri.scheme != "https" || uri.host == null || uri.userInfo != null ||
        uri.rawPath !in setOf("", "/") || uri.query != null || uri.fragment != null ||
        (uri.port != -1 && uri.port !in 1..65535)
    ) return null
    return Destination(origin.trimEnd('/'), token)
}

internal fun managedPolicy(context: Context): Policy = runCatching {
    val values = context.getSystemService(RestrictionsManager::class.java).applicationRestrictions
    Policy(
        values.getBoolean("release_health_enabled", true),
        destination(values.getString("release_health_origin"), values.getString("release_health_write_token")),
    )
}.getOrDefault(Policy(false, null))

internal fun shouldRetry(status: Int) = status == 429 || status in 500..599

internal fun healthRequest(target: Destination, record: HealthRecord) =
    uploadRequest(target, "/v1/release-health", record.payload())

internal fun journeyRequest(target: Destination, record: Journey) =
    uploadRequest(target, "/v1/journeys", record.payload())

private fun uploadRequest(target: Destination, path: String, payload: String): Request = Request.Builder()
    .url(target.origin + path)
    .header("Authorization", "Bearer " + target.token)
    .post(payload.toRequestBody("application/json".toMediaType()))
    .build()

class HealthWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val store = (applicationContext as HealthApplication).health
        val client = OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(10, TimeUnit.SECONDS).build()
        while (!isStopped) {
            val item = store.next() ?: break
            val target = store.refresh().destination ?: break
            val retry = try {
                val call = client.newCall(when (item) {
                    is Pending -> healthRequest(target, item.record)
                    is Journey -> journeyRequest(target, item)
                })
                if (!store.authorize(item, target, call::cancel)) break
                call.execute().use { shouldRetry(it.code) }
            } catch (_: IOException) {
                true
            } catch (_: IllegalArgumentException) {
                false
            }
            if (store.finish(item, retry)) return Result.retry()
        }
        return Result.success()
    }

    companion object {
        internal fun schedule(context: Context) {
            val work = OneTimeWorkRequestBuilder<HealthWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("release_health", ExistingWorkPolicy.APPEND_OR_REPLACE, work)
        }
    }
}
