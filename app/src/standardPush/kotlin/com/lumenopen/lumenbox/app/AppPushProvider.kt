package com.lumenopen.lumenbox.app

import android.content.Context
import com.lumenopen.lumenbox.push.DevicePushSyncCoordinator
import com.lumenopen.lumenbox.push.PushGatewayClient
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport

internal object AppPushProvider {
    const val includesNativeChannel = false
    const val personalWakeSupported = false

    fun coordinator(
        context: Context,
        store: InstallationStore,
        transportForConnection: (String) -> ApiTransport?,
    ) = DevicePushSyncCoordinator(store, PushGatewayClient(store), transportForConnection = transportForConnection)
}
