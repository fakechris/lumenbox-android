package com.lumenopen.lumenbox.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.IBinder
import com.lumenopen.lumenbox.app.security.AndroidKeyStoreVault
import com.lumenopen.lumenbox.app.security.MeAppLockController
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.contract.WakePayload
import com.lumenopen.lumenbox.push.DevicePushSyncCoordinator
import com.lumenopen.lumenbox.push.DisplayedNotification
import com.lumenopen.lumenbox.push.NativePushRegistrationToken
import com.lumenopen.lumenbox.push.NotificationQuickAction
import com.lumenopen.lumenbox.push.PushChannelKind
import com.lumenopen.lumenbox.push.PushGatewayClient
import com.lumenopen.lumenbox.push.WakeNotificationCoordinator
import com.lumenopen.lumenbox.relay.WebSocketRelayConnector
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.session.PersonalMacSessionCoordinator
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared notification constants & Android notification channel / `Notification.Builder` helper (`docs/110 §5.3`).
 */
object LumenBoxMessagingBridge {
    private const val NOTIFICATION_ID = 1000
    private const val REQUEST_ALLOW_ONCE = 1001
    private const val REQUEST_LATER = 1002
    const val CHANNEL_ID = "lumenbox_needs_you"
    const val ACTION_PUSH_WAKE = "com.lumenopen.lumenbox.action.PUSH_WAKE"
    const val ACTION_PUSH_NEW_TOKEN = "com.lumenopen.lumenbox.action.PUSH_NEW_TOKEN"
    const val EXTRA_CONN_ID = "connId"
    const val EXTRA_SEQ = "seq"
    const val EXTRA_NATIVE_TOKEN = "nativePushToken"
    const val EXTRA_PUSH_CHANNEL = "pushChannel"
    /** A notification's buttons (`INV-2276`), and what each carries. */
    const val ACTION_ALLOW_ONCE = "com.lumenopen.lumenbox.action.NOTIFICATION_ALLOW_ONCE"
    const val ACTION_LATER = "com.lumenopen.lumenbox.action.NOTIFICATION_LATER"
    internal const val EXTRA_CONNECTION_ID = "notificationConnectionId"
    internal const val EXTRA_ITEM_ID = "notificationItemId"
    internal const val EXTRA_NOTICE_KEY = "notificationKey"

    fun ensureNotificationChannel(context: Context): NotificationManager {
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.push_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.push_channel_description)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        mgr.createNotificationChannel(channel)
        return mgr
    }

    internal fun cancelConnectionNotifications(context: Context, connId: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        for (posted in manager.activeNotifications) {
            if (posted.id == NOTIFICATION_ID && posted.tag?.substringBeforeLast(':') == connId) {
                manager.cancel(posted.tag, posted.id)
            }
        }
    }

    /** Takes one notice down: it was answered, or put off, from one of its buttons. */
    internal fun cancelNotification(context: Context, notificationKey: String) {
        context.getSystemService(NotificationManager::class.java).cancel(notificationKey, NOTIFICATION_ID)
    }

    fun postSystemNotification(
        context: Context,
        displayed: DisplayedNotification,
        onlyIfAlreadyPosted: Boolean = false,
    ): Boolean {
        val mgr = ensureNotificationChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        if (!mgr.areNotificationsEnabled() ||
            mgr.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE
        ) return false
        val tag = displayed.notificationKey
        if (onlyIfAlreadyPosted && mgr.activeNotifications.none { it.id == NOTIFICATION_ID && it.tag == tag }) {
            return false
        }

        val contentIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            displayed.deepLinkUri?.let { data = Uri.parse(it) }
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val publicVersion = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(displayed.publicLockScreenTitle)
            .setContentText(displayed.publicLockScreenBody)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .build()

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(displayed.title)
            .setContentText(displayed.body)
            .setStyle(Notification.BigTextStyle().bigText(displayed.body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(!displayed.isGenericFallback)

        // On a lock screen that hides content these stand on the private version alone; the public
        // one, above, has no buttons.
        displayed.quickAction?.let { quickAction ->
            builder.addAction(
                notificationAction(context, ACTION_ALLOW_ONCE, REQUEST_ALLOW_ONCE, displayed.notificationKey, quickAction, answers = true),
            )
            builder.addAction(
                notificationAction(context, ACTION_LATER, REQUEST_LATER, displayed.notificationKey, quickAction, answers = false),
            )
        }

        if (displayed.redactOnLockScreen) {
            builder.setVisibility(Notification.VISIBILITY_PRIVATE)
            builder.setPublicVersion(publicVersion)
        } else {
            builder.setVisibility(Notification.VISIBILITY_PUBLIC)
        }

        return try {
            mgr.notify(tag, NOTIFICATION_ID, builder.build())
            true
        } catch (_: SecurityException) {
            false
        }
    }

    /**
     * A notification's button (`INV-2276`). Its intent names the notice and the card, and nothing
     * of what the card says; it is sent by the notification manager on this app's behalf alone.
     * One that answers goes to the system as needing an unlocked phone: where the system asks, it
     * shows the lock and sends nothing until the phone's credential was given.
     */
    private fun notificationAction(
        context: Context,
        action: String,
        request: Int,
        notificationKey: String,
        quickAction: NotificationQuickAction,
        answers: Boolean,
    ): Notification.Action {
        val intent = Intent(context, NotificationActionReceiver::class.java)
            .setAction(action)
            .setData(Uri.parse("lumenbox://notification/${Uri.encode(notificationKey)}/$request"))
            .putExtra(EXTRA_CONNECTION_ID, quickAction.connectionId)
            .putExtra(EXTRA_ITEM_ID, quickAction.itemId)
            .putExtra(EXTRA_NOTICE_KEY, notificationKey)
        val pending = PendingIntent.getBroadcast(
            context,
            request,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val label = if (answers) R.string.inbox_allow_once else R.string.notification_action_later
        return Notification.Action.Builder(
            Icon.createWithResource(context, android.R.drawable.ic_dialog_info),
            context.getString(label),
            pending,
        ).apply {
            if (answers && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAuthenticationRequired(true)
        }.build()
    }
}

/**
 * Real Android two-phase Wake-Only background push service (`docs/110 §5.3–§5.4`, INV-2259).
 *
 * Accepts zero-content `{ connId, seq }` wake intents and native token rotation events from both
 * Google FCM and domestic OEM vendor system push adapters:
 * 1. **Phase 1 (Immediate)**: Synchronously posts a generic fallback notification via
 *    [LumenBoxMessagingBridge.postSystemNotification] before starting any network I/O.
 * 2. **Phase 2 (Authoritative Pull)**: Connects directly to the matching organisation server (HTTPS
 *    with `CrossProcessFileLock` token refresh) or personal Mac (`Noise_IK` session), fetches
 *    `GET /api/v1/notifications/{seq}`, and updates the notification in place while enforcing
 *    lock-screen redaction (`VISIBILITY_PRIVATE` + redacted `publicVersion`).
 */
class LumenBoxMessagingService : Service() {
    companion object {
        private const val BACKGROUND_PULL_TIMEOUT_MS = 9_000L

        fun enqueueWake(context: Context, wake: WakePayload) {
            val intent = Intent(context, LumenBoxMessagingService::class.java).apply {
                action = LumenBoxMessagingBridge.ACTION_PUSH_WAKE
                putExtra(LumenBoxMessagingBridge.EXTRA_CONN_ID, wake.connId)
                putExtra(LumenBoxMessagingBridge.EXTRA_SEQ, wake.seq.toString())
            }
            runCatching { context.startService(intent) }
        }

        fun enqueueNativeTokenRefresh(
            context: Context,
            channel: PushChannelKind,
            nativeToken: String,
        ) {
            val intent = Intent(context, LumenBoxMessagingService::class.java).apply {
                action = LumenBoxMessagingBridge.ACTION_PUSH_NEW_TOKEN
                putExtra(LumenBoxMessagingBridge.EXTRA_PUSH_CHANNEL, channel.wireName)
                putExtra(LumenBoxMessagingBridge.EXTRA_NATIVE_TOKEN, nativeToken)
            }
            runCatching { context.startService(intent) }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = AtomicInteger(0)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelfIfIdle(startId)
            return START_NOT_STICKY
        }

        activeJobs.incrementAndGet()
        serviceScope.launch {
            try {
                when (intent.action) {
                    LumenBoxMessagingBridge.ACTION_PUSH_NEW_TOKEN -> handleNewNativeToken(intent)
                    else -> handleWakeIntent(intent)
                }
            } finally {
                if (activeJobs.decrementAndGet() <= 0) {
                    stopSelfResult(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private suspend fun handleWakeIntent(intent: Intent) {
        val appCtx = applicationContext
        val store = AppInstallationStore.get(appCtx)
        val orgCoordinator = buildBackgroundOrganisationCoordinator(appCtx, store)
        var transientPersonalCoordinator: PersonalMacSessionCoordinator? = null

        val wakeCoordinator = WakeNotificationCoordinator(
            store = store,
            transportForConnection = { conn ->
                resolveBackgroundTransport(
                    appCtx = appCtx,
                    store = store,
                    orgCoordinator = orgCoordinator,
                    conn = conn,
                    onPersonalCoordinatorCreated = { transientPersonalCoordinator = it },
                )
            },
            postOrUpdateNotification = { displayed ->
                LumenBoxMessagingBridge.postSystemNotification(appCtx, displayed, onlyIfAlreadyPosted = displayed.quickAction != null)
            },
            quickActionFor = { connection, transport, itemId ->
                NotificationQuickActions.forWake(store, connection, transport, itemId, appLockOn = MeAppLockController.lockIsOn(appCtx))
            },
        )

        val dataMap = extractWakeDataMap(intent)
        val wake = wakeCoordinator.parseWakeEnvelope(dataMap) ?: return
        try {
            withTimeoutOrNull(BACKGROUND_PULL_TIMEOUT_MS) {
                wakeCoordinator.handleWakeMessage(wake)
            }
        } finally {
            transientPersonalCoordinator?.closeActiveSession()
        }
    }

    private suspend fun handleNewNativeToken(intent: Intent) {
        val nativeToken = intent.getStringExtra(LumenBoxMessagingBridge.EXTRA_NATIVE_TOKEN)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return
        val channelRaw = intent.getStringExtra(LumenBoxMessagingBridge.EXTRA_PUSH_CHANNEL).orEmpty()
        val channel = PushChannelKind.fromWire(channelRaw)

        val appCtx = applicationContext
        val store = AppInstallationStore.get(appCtx)
        val orgCoordinator = buildBackgroundOrganisationCoordinator(appCtx, store)
        val gatewayClient = PushGatewayClient(store = store)
        val syncCoordinator = DevicePushSyncCoordinator(
            store = store,
            gatewayClient = gatewayClient,
            channelAdapters = listOf(
                com.lumenopen.lumenbox.push.NativePushChannelAdapter {
                    NativePushRegistrationToken(channel = channel, nativeToken = nativeToken)
                }
            ),
            transportForConnection = { connId ->
                val conn = store.findById(connId)
                if (conn?.kind == InstallationConnection.Kind.ORGANISATION) {
                    orgCoordinator.transportForOrganisation(connId)
                } else {
                    null
                }
            },
        )
        runCatching {
            syncCoordinator.ensureCapabilityToken()
            syncCoordinator.syncAllConnections()
        }
    }

    private suspend fun resolveBackgroundTransport(
        appCtx: Context,
        store: InstallationStore,
        orgCoordinator: OrganisationSessionCoordinator,
        conn: InstallationConnection,
        onPersonalCoordinatorCreated: (PersonalMacSessionCoordinator) -> Unit,
    ): ApiTransport? {
        return when (conn.kind) {
            InstallationConnection.Kind.ORGANISATION ->
                orgCoordinator.transportForOrganisation(conn.id)

            InstallationConnection.Kind.PERSONAL_MAC -> {
                val personal = buildBackgroundPersonalCoordinator(appCtx, store)
                onPersonalCoordinatorCreated(personal)
                runCatching { personal.reconnect() }.getOrNull() ?: return null
                personal.activeApiTransport()
            }
        }
    }

    private fun extractWakeDataMap(intent: Intent): Map<String, String> {
        val extras = intent.extras ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (key in extras.keySet()) {
            val strVal = extras.getString(key) ?: when {
                extras.containsKey(key) -> extras.getLong(key, Long.MIN_VALUE)
                    .takeIf { it != Long.MIN_VALUE }
                    ?.toString()
                else -> null
            }
            if (strVal != null) {
                out[key] = strVal
            }
        }
        return out
    }

    private fun stopSelfIfIdle(startId: Int) {
        if (activeJobs.get() <= 0) {
            stopSelfResult(startId)
        }
    }
}

internal fun buildBackgroundOrganisationCoordinator(
    appContext: Context,
    store: InstallationStore,
): OrganisationSessionCoordinator {
    val vault = AndroidKeyStoreVault(appContext)
    val lockDir = File(appContext.noBackupFilesDir, "locks")
    val request = OrganisationSessionCoordinator.Companion::defaultHttpsRoundTrip
    val oauthClient = PkceOAuthClient(
        unauthenticatedRoundTrip = { origin, req -> request(origin, req, req.headersWithIdempotencyKey()) },
    )
    val tokenManager = OrganisationTokenManager(
        store = store,
        vault = vault,
        lockDirectory = lockDir,
        refreshRoundTrip = { origin, req -> request(origin, req, req.headersWithIdempotencyKey()) },
    )
    return OrganisationSessionCoordinator(store = store, vault = vault, oauthClient = oauthClient, tokenManager = tokenManager)
}

internal fun buildBackgroundPersonalCoordinator(
    appContext: Context,
    store: InstallationStore,
): PersonalMacSessionCoordinator = PersonalMacSessionCoordinator(
    store = store,
    connector = WebSocketRelayConnector(lanDiscovery = NsdLanDiscoveryProvider(appContext)),
    vault = AndroidKeyStoreVault(appContext),
    lockDirectory = File(appContext.noBackupFilesDir, "locks"),
)

internal suspend fun PersonalMacSessionCoordinator.reconnectPairedPushTransport(
    connection: InstallationConnection,
    store: InstallationStore,
    publishPresence: Boolean = true,
): ApiTransport? {
    if (connection.personalMetadata?.signedIn != true || store.findById(connection.id)?.connId != connection.connId) return null
    activePairedDeviceTransport(connection.connId)?.let { return it }
    return withPairedPushReconnectDeadline {
        reconnectPairedDeviceTransport(connection.connId, publishPresence)
    }
}

internal suspend fun <T> withPairedPushReconnectDeadline(reconnect: suspend () -> T): T? =
    try {
        withTimeoutOrNull(8_000) { reconnect() }
    } catch (_: TimeoutCancellationException) {
        // The relay handshake can have its own shorter deadline. A caller cancellation still propagates.
        currentCoroutineContext().ensureActive()
        null
    }

private fun TransportRequest.headersWithIdempotencyKey(): Map<String, String> =
    idempotencyKey?.let { headers + ("Idempotency-Key" to it) } ?: headers
