package com.lumenopen.lumenbox.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.FileProvider
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.DeliverablePreviewTicket
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.words.failureText
import kotlinx.coroutines.launch
import java.io.File

/** How a deliverable is opened outside the app (`INV-2762`). */
internal enum class DeliverableOpening {
    /** Its link is one a browser can reach: a tab, and nothing of this phone's own goes with it. */
    IN_A_BROWSER_TAB,

    /** Its link is a path on the installation: read through the installation, then handed to the app that shows its kind of file. */
    THROUGH_THE_INSTALLATION,
}

/**
 * A ticket's link is either absolute — an address a browser can go to — or a path on the
 * installation (`/api/v1/deliverables/…`), which means nothing to a browser: no origin comes
 * with it. The second is not a browser's to open.
 */
internal fun deliverableOpening(url: String): DeliverableOpening =
    if (url.startsWith("https://") || url.startsWith("http://")) DeliverableOpening.IN_A_BROWSER_TAB else DeliverableOpening.THROUGH_THE_INSTALLATION

/** The name a deliverable is kept under in the cache: its own title, cut to what a file name holds. */
internal fun deliverableFileName(ticket: DeliverablePreviewTicket): String {
    val title = ticket.title.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim(' ', '_', '.', '-').take(80)
    return ticket.id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40) + "-" + title.ifBlank { "file" }
}

internal fun deliverableViewerType(mimeType: String): String =
    mimeType.substringBefore(';').trim().lowercase().ifBlank { "application/octet-stream" }

/**
 * Opens a deliverable outside the app (`INV-2762`). A link a browser can reach opens in a private
 * tab, as before. A path on the installation is read through the installation's own transport,
 * kept in the cache, and handed — as a file only the chosen app may read — to the app that shows
 * its kind; a path handed to a browser would go nowhere, since no origin comes with it. What
 * cannot be had throws, with the failure the caller already shows.
 */
internal suspend fun openDeliverableExternally(context: Context, coordinator: ConversationAndBoardCoordinator, ticket: DeliverablePreviewTicket) {
    if (deliverableOpening(ticket.url) == DeliverableOpening.IN_A_BROWSER_TAB) {
        CustomTabsIntent.Builder()
            .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
            .build()
            .launchUrl(context, Uri.parse(ticket.url))
        return
    }
    val bytes = coordinator.downloadDeliverable(ticket)
    val folder = File(context.cacheDir, "deliverables").apply { mkdirs() }
    // What was opened before is not kept: a deliverable's bytes belong in the app's memory, not in its cache for long.
    folder.listFiles()?.forEach { old -> if (old.lastModified() < System.currentTimeMillis() - 3_600_000L) old.delete() }
    val file = File(folder, deliverableFileName(ticket))
    file.writeBytes(bytes)
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val view = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, deliverableViewerType(ticket.mimeType))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(view)
}

/**
 * Opens a deliverable outside the app from a composable's callback (`INV-2762`): the reading is
 * made in the activity's own scope, off the main thread, and what goes wrong is said by
 * [onFailure] in words. A coroutine's own cancellation is passed on.
 */
internal fun openOutsideApp(
    // Null where the caller has no coordinator of the installation (a conversation opened without one): then nothing can be opened.
    coordinator: ConversationAndBoardCoordinator?,
    ticket: DeliverablePreviewTicket,
    context: Context,
    onFailure: (String) -> Unit,
) {
    val owner = context as? LifecycleOwner ?: return
    if (coordinator == null) {
        onFailure(context.getString(R.string.work_detail_preview_unavailable))
        return
    }
    owner.lifecycleScope.launch {
        try {
            openDeliverableExternally(context, coordinator, ticket)
        } catch (err: kotlin.coroutines.cancellation.CancellationException) {
            throw err
        } catch (_: ActivityNotFoundException) {
            onFailure(context.getString(R.string.work_detail_preview_no_viewer))
        } catch (err: Throwable) {
            onFailure(err.failureText(context) ?: context.getString(R.string.work_detail_preview_unavailable))
        }
    }
}
