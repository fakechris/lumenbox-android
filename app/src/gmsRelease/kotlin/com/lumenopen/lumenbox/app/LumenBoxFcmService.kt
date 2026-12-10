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
import com.lumenopen.lumenbox.app.security.MeAppLockController
import com.lumenopen.lumenbox.contract.WakePayload
import com.lumenopen.lumenbox.push.PushNotificationLevel
import com.lumenopen.lumenbox.push.WakeNotificationCoordinator
import com.lumenopen.lumenbox.session.PersonalMacSessionCoordinator
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

class LumenBoxFcmService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val wake = parseFcmWake(message.data) ?: return
        val store = AppInstallationStore.get(applicationContext)
        val connection = store.findByConnId(wake.connId)?.takeIf { it.supportsFcmWake() } ?: return
        val preferences = AppPushProvider.coordinator(applicationContext, store) { null }.readPreferences(connection.id)
        if (preferences.level == PushNotificationLevel.OFF) return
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
        val wake = WakePayload(connId, seq)
        val connection = store.findByConnId(connId)?.takeIf { it.supportsFcmWake() } ?: run {
            LumenBoxMessagingBridge.cancelConnectionNotifications(applicationContext, connId)
            return@withContext Result.success()
        }
        val preferences = AppPushProvider.coordinator(applicationContext, store) { null }
        if (preferences.readPreferences(connection.id).level == PushNotificationLevel.OFF) return@withContext Result.success()
        val transports = FcmDeviceTransports(applicationContext, store)
        try {
            WakeNotificationCoordinator(
                store,
                transportForConnection = { transports.forConnection(it) },
                fallbackBody = applicationContext.getString(R.string.push_item_pending),
                quickActionFor = { connection, transport, itemId ->
                    NotificationQuickActions.forWake(store, connection, transport, itemId, appLockOn = MeAppLockController.lockIsOn(applicationContext))
                },
            ) { displayed ->
                if (preferences.readPreferences(connection.id).level != PushNotificationLevel.OFF) {
                    LumenBoxMessagingBridge.postSystemNotification(applicationContext, displayed, onlyIfAlreadyPosted = true)
                }
            }.enrich(wake)
        } catch (cancelled: CancellationException) {
            if (!currentCoroutineContext().isActive || store.findByConnId(connId) != null) throw cancelled
        } finally {
            transports.close()
            if (connection.kind == InstallationConnection.Kind.PERSONAL_MAC && store.findByConnId(connId) == null) {
                LumenBoxMessagingBridge.cancelConnectionNotifications(applicationContext, connId)
            }
        }
        Result.success()
    }
}

class FcmRegistrationWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = AppInstallationStore.get(applicationContext)
        val transports = FcmDeviceTransports(applicationContext, store)
        var retry = false
        try {
            for (connection in store.listConnections().filter { it.supportsFcmWake() }) {
                try {
                    val transport = transports.forConnection(connection)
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

private class FcmDeviceTransports(private val app: Context, private val store: InstallationStore) {
    private val organisation by lazy { buildBackgroundOrganisationCoordinator(app, store) }
    private var personal: PersonalMacSessionCoordinator? = null

    suspend fun forConnection(connection: InstallationConnection): ApiTransport? =
        when (connection.kind) {
            InstallationConnection.Kind.ORGANISATION ->
                organisation.transportForOrganisation(connection.id, connection.connId)
            InstallationConnection.Kind.PERSONAL_MAC -> {
                val coordinator = personal ?: buildBackgroundPersonalCoordinator(app, store).also { personal = it }
                coordinator.reconnectPairedPushTransport(connection, store, publishPresence = false)
            }
        }

    fun close() = personal?.closeActiveSession()
}

private val fcmConnectionId = Regex("[A-Za-z0-9._:-]{4,128}")

internal fun parseFcmWake(data: Map<String, String>): WakePayload? {
    if (data.keys != setOf("kind", "connId", "seq") || data["kind"] != "wake") return null
    val connId = data["connId"]?.takeIf(fcmConnectionId::matches) ?: return null
    val seq = data["seq"]?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
    return WakePayload(connId, seq)
}
