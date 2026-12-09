package com.lumenopen.lumenbox.app

import android.content.Context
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
import com.lumenopen.lumenbox.contract.WakePayload
import com.lumenopen.lumenbox.push.PushNotificationLevel
import com.lumenopen.lumenbox.push.WakeNotificationCoordinator
import com.lumenopen.lumenbox.storage.InstallationConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class LumenBoxFcmService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val wake = parseFcmWake(message.data) ?: return
        val store = AppInstallationStore.get(applicationContext)
        val connection = store.findByConnId(wake.connId) ?: return
        if (connection.kind != InstallationConnection.Kind.ORGANISATION) return
        val preferences = AppPushProvider.coordinator(applicationContext, store) { null }.readPreferences(connection.id)
        if (preferences.level == PushNotificationLevel.OFF) return
        var posted = false
        WakeNotificationCoordinator(
            store,
            transportForConnection = { null },
            fallbackBody = getString(R.string.push_item_pending),
        ) { displayed ->
            posted = LumenBoxMessagingBridge.postSystemNotification(applicationContext, displayed)
        }.postFallback(wake)
        if (!posted) return
        val work = OneTimeWorkRequestBuilder<FcmWakeWorker>()
            .setInputData(workDataOf("connId" to wake.connId, "seq" to wake.seq))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && message.priority == RemoteMessage.PRIORITY_HIGH) {
            work.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        WorkManager.getInstance(applicationContext).enqueueUniqueWork(
            "fcm-wake:${wake.connId}:${wake.seq}", ExistingWorkPolicy.KEEP, work.build(),
        )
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
        val store = AppInstallationStore.get(applicationContext)
        val connection = store.findByConnId(connId) ?: return@withContext Result.success()
        if (connection.kind != InstallationConnection.Kind.ORGANISATION) return@withContext Result.success()
        val org = buildBackgroundOrganisationCoordinator(applicationContext, store)
        val preferences = AppPushProvider.coordinator(applicationContext, store) { null }
        if (preferences.readPreferences(connection.id).level == PushNotificationLevel.OFF) return@withContext Result.success()
        WakeNotificationCoordinator(
            store,
            transportForConnection = { org.transportForOrganisation(it.id, connId) },
            fallbackBody = applicationContext.getString(R.string.push_item_pending),
        ) { displayed ->
            if (preferences.readPreferences(connection.id).level != PushNotificationLevel.OFF) {
                LumenBoxMessagingBridge.postSystemNotification(applicationContext, displayed, onlyIfAlreadyPosted = true)
            }
        }.enrich(WakePayload(connId, seq))
        Result.success()
    }
}

class FcmRegistrationWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = AppInstallationStore.get(applicationContext)
        val org = buildBackgroundOrganisationCoordinator(applicationContext, store)
        var retry = false
        for (connection in store.listConnections().filter { it.kind == InstallationConnection.Kind.ORGANISATION }) {
            val push = AppPushProvider.coordinator(applicationContext, store) { id ->
                org.transportForOrganisation(id, connection.connId)
            }
            try {
                if (!push.syncConnectionPush(connection.id)) retry = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                retry = true
            }
        }
        if (retry && runAttemptCount < 3) Result.retry() else Result.success()
    }
}

private val fcmConnectionId = Regex("[A-Za-z0-9._:-]{4,128}")

internal fun parseFcmWake(data: Map<String, String>): WakePayload? {
    if (data.keys != setOf("kind", "connId", "seq") || data["kind"] != "wake") return null
    val connId = data["connId"]?.takeIf(fcmConnectionId::matches) ?: return null
    val seq = data["seq"]?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
    return WakePayload(connId, seq)
}
