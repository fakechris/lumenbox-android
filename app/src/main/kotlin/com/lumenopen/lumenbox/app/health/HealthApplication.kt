package com.lumenopen.lumenbox.app.health

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import com.lumenopen.lumenbox.app.BuildConfig
import kotlinx.serialization.encodeToString

class HealthApplication : Application() {
    internal val health by lazy { HealthStore(this) }

    override fun onCreate() {
        super.onCreate()
        runCatching {
            health.start()
            ContextCompat.registerReceiver(
                this,
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        health.refresh()
                    }
                },
                IntentFilter(Intent.ACTION_APPLICATION_RESTRICTIONS_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }
}

internal class HealthStore(private val app: Application) {
    private val guard = app.getSharedPreferences("launch_guard", Context.MODE_PRIVATE)
    private val prefs = app.getSharedPreferences("release_health", Context.MODE_PRIVATE)
    private var launched = false
    private var safe = false
    private var ready = false

    // Count only foreground launches. A worker waking a new process isn't a failed UI start.
    @Synchronized
    fun begin(): Boolean {
        if (!launched) {
            launched = true
            val count = guard.getInt("attempts", 0)
            safe = count >= 2
            guard.edit().putInt("attempts", (count + 1).coerceAtMost(2)).commit()
            update { it.copy(safeMode = safe, startup = if (safe) "unknown" else "pending") }
        }
        return safe
    }

    @Synchronized
    fun retry() {
        safe = false
        update { it.copy(startup = "pending") }
    }

    @Synchronized
    fun drawn() {
        if (safe || ready) return
        ready = true
        guard.edit().clear().commit()
        update { it.copy(startup = "ready") }
    }

    private fun exit(id: String): Exit {
        if (Build.VERSION.SDK_INT < 30) return Exit.UNKNOWN
        return runCatching {
            val manager = app.getSystemService(ActivityManager::class.java)
            val info = manager.getHistoricalProcessExitReasons(null, 0, 16)
                .firstOrNull { it.processStateSummary?.decodeToString() == id }
            when (info?.reason) {
                ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> Exit.CRASH
                ApplicationExitInfo.REASON_ANR -> Exit.ANR
                ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_EXIT_SELF -> Exit.NORMAL
                else -> Exit.UNKNOWN
            }
        }.getOrDefault(Exit.UNKNOWN)
    }

    private fun current() = prefs.getString("current", null)?.let {
        runCatching { codec.decodeFromString<HealthRecord>(it) }.getOrNull()
    }

    @Synchronized
    private fun update(change: (HealthRecord) -> HealthRecord) {
        current()?.let { prefs.edit().putString("current", codec.encodeToString(change(it))).commit() }
    }

    @Synchronized
    fun start() {
        val policy = refresh()
        if (!policy.enabled) return
        val previous = current()
        val record = HealthRecord(
            BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toString(),
            Build.VERSION.SDK_INT, channel(BuildConfig.BUILD_TYPE),
        )
        val editor = prefs.edit().putString("current", codec.encodeToString(record))
        if (previous != null) {
            val terminal = previous.terminal(exit(previous.id))
            editor.putString("last", codec.encodeToString(terminal))
            if (policy.destination != null && prefs.getString("authorized", null) == policy.destination.origin) {
                editor.putString("queue", codec.encodeToString((queue() + Pending(terminal)).takeLast(16)))
            }
        }
        editor.putString("authorized", policy.destination?.origin).commit()
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching { app.getSystemService(ActivityManager::class.java).setProcessStateSummary(record.id.toByteArray()) }
        }
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        if (handler != null) {
            Thread.setDefaultUncaughtExceptionHandler { thread, cause ->
                try {
                    runCatching { update { it.copy(session = "crash", stackHash = stackHash(cause.stackTrace)) } }
                } finally {
                    handler.uncaughtException(thread, cause)
                }
            }
        }
        if (queue().isNotEmpty()) HealthWorker.schedule(app)
    }

    var settings by androidx.compose.runtime.mutableStateOf(HealthSettings(false, false, null, false))
        private set

    private val choices = app.getSharedPreferences("health_choices", Context.MODE_PRIVATE)
    private var cancel: (() -> Unit)? = null

    @Synchronized
    fun refresh(enabled: Boolean? = null, shareWith: String? = null): Policy {
        val managed = managedPolicy(app)
        if (enabled != null) choices.edit().putBoolean("enabled", enabled).commit()
        val saved = choices.getString("share", null)
        val policy = managed.effective(choices.getBoolean("enabled", true), shareWith ?: saved)
        val destination = policy.destination
        if (saved != destination?.origin) choices.edit().putString("share", destination?.origin).commit()
        settings = HealthSettings(managed.enabled, policy.enabled, managed.destination?.origin, destination != null)
        if (destination == null || prefs.getString("authorized", null) != destination.origin) {
            cancel?.invoke()
            if (!policy.enabled) {
                prefs.edit().clear().commit()
                if (Build.VERSION.SDK_INT >= 30) {
                    runCatching { app.getSystemService(ActivityManager::class.java).setProcessStateSummary(null) }
                }
            } else prefs.edit().remove("queue").remove("authorized").commit()
        }
        return policy
    }

    private fun queue(): List<Pending> = runCatching {
        codec.decodeFromString<List<Pending>>(prefs.getString("queue", null) ?: "[]")
    }.getOrDefault(emptyList())

    @Synchronized
    fun next(): Pending? = if (refresh().destination != null) queue().firstOrNull() else null

    @Synchronized
    fun authorize(item: Pending, destination: Destination, onCancel: () -> Unit): Boolean {
        if (refresh().destination != destination || queue().firstOrNull() != item) return false
        cancel = onCancel
        return true
    }

    @Synchronized
    fun finish(item: Pending, retry: Boolean): Boolean {
        cancel = null
        val items = queue()
        if (items.firstOrNull() != item) return false
        val keep = retry && item.attempts < 2
        val remaining = if (keep) listOf(item.copy(attempts = item.attempts + 1)) + items.drop(1) else items.drop(1)
        prefs.edit().putString("queue", codec.encodeToString(remaining)).commit()
        return keep
    }
}
