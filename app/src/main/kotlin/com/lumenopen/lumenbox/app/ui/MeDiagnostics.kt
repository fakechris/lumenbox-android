package com.lumenopen.lumenbox.app.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.lumenopen.lumenbox.app.share.ShareReceiverActivity
import com.lumenopen.lumenbox.me.ConnectionFailure
import com.lumenopen.lumenbox.me.ConnectionStatus
import com.lumenopen.lumenbox.me.ConnectionStatuses
import com.lumenopen.lumenbox.me.DiagnosticsBundle
import com.lumenopen.lumenbox.push.DevicePushSyncCoordinator
import com.lumenopen.lumenbox.push.PushNotificationLevel
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import java.io.File
import java.time.Instant

/**
 * The diagnostics bundle's way out of the phone (`INV-2763`): what [DiagnosticsBundle.collect]
 * reads, written under the app's cache directory and handed to the system's share panel through a
 * `FileProvider`, so nothing of it is pasted or attached by this app's own code. The bundle holds
 * counts, watermarks, times and the names of states — never a credential, a host name, an
 * installation's name or id, or a word of what was said; `MeTabOnDeviceTest` seeds a connection
 * with canaries and checks the text carries none of them.
 */
object MeDiagnostics {

    /**
     * What a connection's sentence-code is, for the bundle and for the 「我」 tab's rows: the pane's
     * own installation is read from where the pane has it — the personal Mac from its session, an
     * organisation from its presence and the pane's remembered last failure — and every other
     * installation from the presence the store carries.
     */
    fun statusOf(
        connection: InstallationConnection,
        personalState: PersonalMacSessionState?,
        paneConnectionId: String?,
        lastFailures: Map<String, ConnectionFailure>,
    ): ConnectionStatus {
        if (connection.kind == InstallationConnection.Kind.PERSONAL_MAC &&
            connection.id == paneConnectionId &&
            personalState != null
        ) {
            return ConnectionStatuses.of(personalState)
        }
        return ConnectionStatuses.of(connection.presence, lastFailures[connection.id])
    }

    /** What the bundle is built with for the app as installed: its version name and code. */
    fun appVersion(context: Context): Pair<String, Int> {
        val info = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
        val code = info?.let { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it) } ?: 0L
        return (info?.versionName ?: "") to code.toInt()
    }

    /**
     * Builds the bundle and writes it under the cache directory; answers the file, or `null` when
     * nothing could be written. The file carries no installation's name, host or id, so its name
     * need not either.
     */
    fun export(
        context: Context,
        store: InstallationStore,
        statusOf: (InstallationConnection) -> ConnectionStatus,
        pushLevelOf: (String) -> PushNotificationLevel,
    ): File? {
        val (versionName, versionCode) = appVersion(context)
        val text = DiagnosticsBundle.text(
            builtAt = Instant.now(),
            appVersion = versionName,
            appBuild = versionCode,
            installations = DiagnosticsBundle.collect(store, statusOf, pushLevelOf),
        )
        val directory = File(context.cacheDir, "diagnostics")
        return runCatching {
            directory.mkdirs()
            val file = File(directory, "lumenbox-diagnostics-${System.currentTimeMillis()}.ndjson")
            file.writeText(text, Charsets.UTF_8)
            file
        }.getOrNull()
    }

    /**
     * Hands a file to the system's share panel through the `FileProvider`; answers whether the
     * panel was opened. This app decides nothing about where the file goes after that.
     */
    fun share(context: Context, file: File): Boolean {
        val authority = "${context.packageName}.diagnostics"
        val uri = runCatching { FileProvider.getUriForFile(context, authority, file) }.getOrNull() ?: return false
        return runCatching {
            context.startActivity(shareChooser(context, uri))
            true
        }.getOrDefault(false)
    }

    /**
     * The system's share panel for one of this app's files. Not back to this app: its own share
     * sheet would be handed the bundle it just made, served by this app's own provider — which it
     * refuses (`INV-2276`). The ask to leave it out stands on the chooser, where the system reads
     * it: `Intent.createChooser` does not carry it over from the send intent inside. And it is an
     * array, as the system reads it (`ChooserActivity`: `getParcelableArrayExtra`): put as a list,
     * it is not seen.
     */
    internal fun shareChooser(context: Context, uri: Uri): Intent = Intent.createChooser(
        Intent(Intent.ACTION_SEND).apply {
            type = "application/x-ndjson"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        },
        null,
    ).apply {
        putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, ShareReceiverActivity::class.java)))
    }

    /** What every installation's level is read with, off the coordinator the shell carries. */
    fun pushLevelOf(coordinator: DevicePushSyncCoordinator?): (String) -> PushNotificationLevel = { connectionId ->
        coordinator?.readPreferences(connectionId)?.level ?: PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS
    }
}
