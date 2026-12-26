package com.lumenopen.lumenbox.transport

import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
internal class SendTrace(
    val consent: String,
    val id: String,
    val submittedAtMs: Long,
    val gms: Boolean,
)

class SendTracing(
    private val gms: Boolean,
    private val consent: () -> String?,
    private val now: () -> Long = System::currentTimeMillis,
) {
    internal fun begin(): SendTrace? = runCatching {
        consent()?.let { SendTrace(it, UUID.randomUUID().toString().replace("-", ""), now(), gms) }
    }.getOrNull()

    // Resolve after authentication, including every retry after a token refresh.
    internal fun header(trace: SendTrace?): (() -> String?)? {
        if (trace == null) return null
        return {
            runCatching {
                if (trace.consent != consent() || now() - trace.submittedAtMs !in 0L until 900_000L) {
                    null
                } else {
                    val platform = if (trace.gms) "android-gms" else "android"
                    "v1:$platform:${trace.id}:${trace.submittedAtMs}"
                }
            }.getOrNull()
        }
    }
}
