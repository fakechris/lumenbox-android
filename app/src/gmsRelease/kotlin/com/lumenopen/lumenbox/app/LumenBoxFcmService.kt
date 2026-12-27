package com.lumenopen.lumenbox.app

import android.content.Context
import com.lumenopen.lumenbox.app.health.Attempt
import com.lumenopen.lumenbox.app.health.End
import com.lumenopen.lumenbox.app.health.Event
import com.lumenopen.lumenbox.app.health.HealthApplication
import com.lumenopen.lumenbox.app.health.journeyEnd
import com.lumenopen.lumenbox.app.health.startJourney
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.lumenopen.lumenbox.app.security.MeAppLockController
import com.lumenopen.lumenbox.contract.WakePayload
import com.lumenopen.lumenbox.push.PushNotificationLevel
import com.lumenopen.lumenbox.push.WakeNotificationCoordinator
import com.lumenopen.lumenbox.storage.InstallationConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

class LumenBoxFcmService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val wake = parseFcmWake(message.data) ?: return
        val attempt = startJourney(Event.NOTIFICATION)
        try {
            handleWake(wake, message.priority, attempt)
        } catch (err: Exception) {
            attempt?.finish(err.journeyEnd())
            throw err
        }
    }

    private fun handleWake(wake: WakePayload, priority: Int, attempt: Attempt?) {
        val store = AppInstallationStore.get(applicationContext)
        val connection = store.findByConnId(wake.connId)?.takeIf { it.supportsFcmWake() } ?: run {
            attempt?.finish(End.AUTH)
            return
        }
        val preferences = AppPushProvider.coordinator(applicationContext, store) { null }.readPreferences(connection.id)
        if (preferences.level == PushNotificationLevel.OFF) {
            attempt?.finish(End.CANCELLED)
            return
        }
        var posted = false
        WakeNotificationCoordinator(
            store,
            transportForConnection = { null },
            fallbackBody = getString(R.string.push_item_pending),
        ) { displayed ->
            if (store.findByConnId(wake.connId)?.id == connection.id) {
                posted = LumenBoxMessagingBridge.postSystemNotification(applicationContext, displayed)
            }
        }.postFallback(wake)
        if (!posted) {
            attempt?.finish(End.UNAVAILABLE)
            return
        }
        val work = OneTimeWorkRequestBuilder<FcmWakeWorker>()
            .setInputData(workDataOf("connId" to wake.connId, "seq" to wake.seq, "journey" to attempt?.id))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && priority == RemoteMessage.PRIORITY_HIGH) {
            work.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        val manager = WorkManager.getInstance(applicationContext)
        val request = work.build()
        val queued = manager.enqueueUniqueWork(
            "fcm-wake:${wake.connId}:${wake.seq}", ExistingWorkPolicy.KEEP, request,
        )
        if (attempt != null) {
            val executor = Dispatchers.IO.asExecutor()
            queued.result.addListener({
                runCatching {
                    queued.result.get()
                    // KEEP may have coalesced this wake with a worker already handling it.
                    if (manager.getWorkInfoById(request.id).get() == null) attempt.finish(End.ABANDONED)
                }.onFailure { attempt.finish(End.UNAVAILABLE) }
            }, executor)
        }
    }

    override fun onNewToken(token: String) {
        val work = OneTimeWorkRequestBuilder<FcmRegistrationWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(applicationContext).enqueueUniqueWork(
            "fcm-token-sync", ExistingWorkPolicy.APPEND_OR_REPLACE, work,
        )
    }
}

class FcmWakeWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val connId = inputData.getString("connId") ?: return@withContext Result.failure()
        val seq = inputData.getLong("seq", -1).takeIf { it >= 0 } ?: return@withContext Result.failure()
        val attempt = inputData.getString("journey")?.let { Attempt((applicationContext as HealthApplication).health, it) }
        try {
            val end = handle(connId, seq)
            attempt?.finish(end)
            Result.success()
        } catch (err: Exception) {
            attempt?.finish(err.journeyEnd())
            throw err
        }
    }

    private suspend fun handle(connId: String, seq: Long): End {
        val store = AppInstallationStore.get(applicationContext)
        val wake = WakePayload(connId, seq)
        val connection = store.findByConnId(connId)?.takeIf { it.supportsFcmWake() } ?: run {
            LumenBoxMessagingBridge.cancelConnectionNotifications(applicationContext, connId)
            return End.AUTH
        }
        val preferences = AppPushProvider.coordinator(applicationContext, store) { null }
        if (preferences.readPreferences(connection.id).level == PushNotificationLevel.OFF) return End.CANCELLED
        val transports = SessionRuntime.acquire(applicationContext)
        try {
            val notice = WakeNotificationCoordinator(
                store,
                transportForConnection = { transports.runtime.transport(it, pairedOnly = true) },
                fallbackBody = applicationContext.getString(R.string.push_item_pending),
                quickActionFor = { connection, transport, itemId ->
                    NotificationQuickActions.forWake(store, connection, transport, itemId, appLockOn = MeAppLockController.lockIsOn(applicationContext))
                },
            ) { displayed ->
                if (preferences.readPreferences(connection.id).level != PushNotificationLevel.OFF) {
                    LumenBoxMessagingBridge.postSystemNotification(applicationContext, displayed, onlyIfAlreadyPosted = true)
                }
            }.enrich(wake)
            return if (notice == null) End.UNAVAILABLE else End.SUCCESS
        } catch (cancelled: CancellationException) {
            if (!currentCoroutineContext().isActive || store.findByConnId(connId) != null) throw cancelled
            return End.AUTH
        } finally {
            transports.close()
            if (connection.kind == InstallationConnection.Kind.PERSONAL_MAC && store.findByConnId(connId) == null) {
                LumenBoxMessagingBridge.cancelConnectionNotifications(applicationContext, connId)
            }
        }
    }
}

class FcmRegistrationWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = AppInstallationStore.get(applicationContext)
        val transports = SessionRuntime.acquire(applicationContext)
        var retry = false
        try {
            for (connection in store.listConnections().filter { it.supportsFcmWake() }) {
                try {
                    val transport = transports.runtime.transport(connection, pairedOnly = true)
                    val push = AppPushProvider.coordinator(applicationContext, store) { id ->
                        transport.takeIf { id == connection.id && store.findById(id)?.connId == connection.connId }
                    }
                    if (!push.syncConnectionPush(connection.id)) retry = true
                } catch (cancelled: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw cancelled
                    if (store.findById(connection.id)?.connId == connection.connId) throw cancelled
                } catch (_: Exception) {
                    retry = true
                } finally {
                    if (connection.kind == InstallationConnection.Kind.PERSONAL_MAC && store.findByConnId(connection.connId) == null) {
                        LumenBoxMessagingBridge.cancelConnectionNotifications(applicationContext, connection.connId)
                    }
                }
            }
        } finally {
            transports.close()
        }
        if (retry && runAttemptCount < 3) Result.retry() else Result.success()
    }
}

internal fun InstallationConnection.supportsFcmWake(): Boolean =
    kind == InstallationConnection.Kind.ORGANISATION || personalMetadata?.signedIn == true

private val fcmConnectionId = Regex("[A-Za-z0-9._:-]{4,128}")

internal fun parseFcmWake(data: Map<String, String>): WakePayload? {
    if (data.keys != setOf("kind", "connId", "seq") || data["kind"] != "wake") return null
    val connId = data["connId"]?.takeIf(fcmConnectionId::matches) ?: return null
    val seq = data["seq"]?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
    return WakePayload(connId, seq)
}
