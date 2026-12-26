package com.lumenopen.lumenbox.app

import android.content.Context
import com.lumenopen.lumenbox.app.health.HealthApplication
import com.lumenopen.lumenbox.app.security.AndroidKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationStore
import java.io.File

internal object AppInstallationStore {
    private var store: InstallationStore? = null

    @Synchronized
    fun get(context: Context): InstallationStore = store ?: InstallationStore(
        sendTracing = (context.applicationContext as? HealthApplication)?.health?.sendTracing,
        onDelivery = (context.applicationContext as? HealthApplication)?.health?.let { it::shareDelivery } ?: { _, _ -> },
        vault = AndroidKeyStoreVault(context.applicationContext),
        rootDirectory = File(context.applicationContext.noBackupFilesDir, "installations"),
    ).also { store = it }
}
