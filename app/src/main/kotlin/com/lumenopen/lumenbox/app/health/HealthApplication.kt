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
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.lumenopen.lumenbox.app.BuildConfig
import com.lumenopen.lumenbox.transport.SendTracing
import java.util.UUID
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
        val saved = journal()
        val recovered = saved.active.fold(saved) { state, attempt ->
            state.finish(attempt.start.id, End.ABANDONED, SystemClock.elapsedRealtime())
        }
        if (saved != recovered) save(recovered)
        if (queue().isNotEmpty() || recovered.queue.isNotEmpty()) HealthWorker.schedule(app)
    }

    var settings by androidx.compose.runtime.mutableStateOf(HealthSettings(false, false, null, false))
        private set

    private val choices = app.getSharedPreferences("health_choices", Context.MODE_PRIVATE)
    private var cancel: (() -> Unit)? = null

    val sendTracing = SendTracing(channel(BuildConfig.BUILD_TYPE) == "gms", ::traceConsent)

    @Synchronized
    private fun traceConsent(): String? {
        if (!refresh().enabled) return null
        return choices.getString("traceConsent", null)
    }

    @Synchronized
    fun refresh(enabled: Boolean? = null, shareWith: String? = null, tracing: Boolean? = null): Policy {
        val managed = managedPolicy(app)
        if (enabled != null) choices.edit().putBoolean("enabled", enabled).commit()
        val saved = choices.getString("share", null)
        val policy = managed.effective(choices.getBoolean("enabled", true), shareWith ?: saved)
        val destination = policy.destination
        if (saved != destination?.origin) choices.edit().putString("share", destination?.origin).commit()
        // Revoking either switch invalidates even offline drafts from the previous opt-in.
        if (!policy.enabled || tracing == false) {
            if (choices.contains("traceConsent")) choices.edit().remove("traceConsent").commit()
        } else if (tracing == true && !choices.contains("traceConsent")) {
            choices.edit().putString("traceConsent", UUID.randomUUID().toString()).commit()
        }
        settings = HealthSettings(
            managed.enabled, policy.enabled, managed.destination?.origin, destination != null,
            tracing = choices.contains("traceConsent"),
        )
        if (destination == null || prefs.getString("authorized", null) != destination.origin) {
            cancel?.invoke()
            if (!policy.enabled) {
                shares.clear()
                prefs.edit().clear().commit()
                if (Build.VERSION.SDK_INT >= 30) {
                    runCatching { app.getSystemService(ActivityManager::class.java).setProcessStateSummary(null) }
                }
            } else if (prefs.contains("authorized") || prefs.contains("queue")) {
                prefs.edit().remove("queue").remove("authorized")
                    .putString("journeys", codec.encodeToString(journal().localOnly())).commit()
            }
        }
        return policy
    }

    private fun queue(): List<Pending> = runCatching {
        codec.decodeFromString<List<Pending>>(prefs.getString("queue", null) ?: "[]")
    }.getOrDefault(emptyList())

    private fun journal() = runCatching {
        codec.decodeFromString<Journal>(prefs.getString("journeys", null) ?: "{}")
    }.getOrDefault(Journal())

    private fun save(state: Journal) {
        prefs.edit().putString("journeys", codec.encodeToString(state)).apply()
    }

    @Synchronized
    fun startJourney(event: Event): Attempt? {
        val policy = refresh()
        if (!policy.enabled) return null
        val build = current() ?: return null
        val share = policy.destination != null && prefs.getString("authorized", null) == policy.destination.origin
        val before = journal()
        val after = before.begin(build, event, SystemClock.elapsedRealtime(), share)
        if (before === after) return null
        save(after)
        if (share) runCatching { HealthWorker.schedule(app) }
        return Attempt(this, after.active.last().start.id)
    }

    // Only the running process knows which outbox receipt belongs to which attempt.
    private val shares = mutableMapOf<String, String>()

    @Synchronized
    fun trackShare(key: String, id: String) {
        if (journal().active.any { it.start.id == id }) shares[key] = id
    }

    @Synchronized
    fun shareDelivery(key: String, accepted: Boolean) {
        val id = shares.remove(key) ?: return
        if (accepted && id in shares.values) return
        runCatching { finishJourney(id, if (accepted) End.SUCCESS else End.OTHER) }
    }

    @Synchronized
    fun finishJourney(id: String, end: End) {
        shares.values.removeAll { it == id }
        if (!refresh().enabled) return
        val before = journal()
        val after = before.finish(id, end, SystemClock.elapsedRealtime())
        if (before === after) return
        save(after)
        if (after.queue != before.queue) HealthWorker.schedule(app)
    }

    @Synchronized
    fun next(): Upload? {
        if (refresh().destination == null) return null
        return queue().firstOrNull() ?: journal().queue.firstOrNull()
    }

    @Synchronized
    fun authorize(item: Upload, destination: Destination, onCancel: () -> Unit): Boolean {
        if (next() != item || refresh().destination != destination) return false
        cancel = onCancel
        return true
    }

    @Synchronized
    fun finish(item: Upload, retry: Boolean): Boolean {
        cancel = null
        if (item is Journey) {
            val state = journal()
            if (state.queue.firstOrNull() != item) return false
            if (!retry) save(state.copy(queue = state.queue.drop(1)))
            return retry
        }
        require(item is Pending)
        val items = queue()
        if (items.firstOrNull() != item) return false
        val keep = retry && item.attempts < 2
        val remaining = if (keep) listOf(item.copy(attempts = item.attempts + 1)) + items.drop(1) else items.drop(1)
        prefs.edit().putString("queue", codec.encodeToString(remaining)).commit()
        return keep
    }
}
