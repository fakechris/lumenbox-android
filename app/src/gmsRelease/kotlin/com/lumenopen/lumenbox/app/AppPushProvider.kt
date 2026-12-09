package com.lumenopen.lumenbox.app

import android.content.Context
import com.google.firebase.messaging.FirebaseMessaging
import com.lumenopen.lumenbox.push.DevicePushSyncCoordinator
import com.lumenopen.lumenbox.push.NativePushChannelAdapter
import com.lumenopen.lumenbox.push.NativePushRegistrationToken
import com.lumenopen.lumenbox.push.PushChannelKind
import com.lumenopen.lumenbox.push.PushGatewayClient
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal object AppPushProvider {
    const val includesNativeChannel = true

    private var gateway: PushGatewayClient? = null

    @Synchronized
    private fun gateway(context: Context, store: InstallationStore): PushGatewayClient =
        gateway ?: PushGatewayClient(
            store = store,
            appId = context.packageName,
            gatewayOriginOverride = context.getString(R.string.gms_gateway_origin),
        ).also { gateway = it }

    fun coordinator(
        context: Context,
        store: InstallationStore,
        transportForConnection: (String) -> ApiTransport?,
    ) = DevicePushSyncCoordinator(
        store = store,
        gatewayClient = gateway(context, store),
        channelAdapters = listOf(NativePushChannelAdapter { nativeToken() }),
        transportForConnection = { id ->
            if (store.findById(id)?.kind == InstallationConnection.Kind.ORGANISATION) {
                transportForConnection(id)
            } else {
                null
            }
        },
    )

    private suspend fun nativeToken(): NativePushRegistrationToken? = suspendCancellableCoroutine { continuation ->
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            val token = if (task.isSuccessful) task.result?.takeIf { it.isNotBlank() } else null
            continuation.resume(token?.let { NativePushRegistrationToken(PushChannelKind.FCM, it) })
        }
    }
}
