package com.lumenopen.lumenbox.app.share

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.OpenableColumns
import android.system.Os
import com.lumenopen.lumenbox.share.RawShare
import com.lumenopen.lumenbox.share.ShareLimits
import com.lumenopen.lumenbox.share.ShareRejectionProblem
import com.lumenopen.lumenbox.share.SharedStream
import com.lumenopen.lumenbox.share.StreamRead
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Reading what another app hands over (`INV-2276`). Which of it goes on is `:core`'s to say
 * (`ShareIntake`); this is the platform's side of it — the intent, the addresses, the bytes — and
 * it tells core what only the platform can: who serves an address, and where it leads.
 */
internal object ShareIntakeReader {
    private val actions = setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)

    /** The suffixes of the providers that serve this app's own files; an address naming one is refused. */
    private val ownProviderSuffixes = listOf("files", "diagnostics")

    fun ownAuthorities(context: Context): Set<String> = ownProviderSuffixes.map { "${context.packageName}.$it" }.toSet()

    /** Whether the intent is a share at all — all that is asked of it while the sheet may be covered by the app lock. */
    fun isAShare(intent: Intent?): Boolean = intent != null && intent.action in actions

    /** What the intent hands over, before anything is read; null when it is not a share. */
    fun read(intent: Intent?): RawShare? {
        if (intent == null || !isAShare(intent)) return null
        val addresses = LinkedHashSet<String>()
        streams(intent).forEach { addresses += it.toString() }
        val clip = intent.clipData
        if (clip != null) {
            for (index in 0 until clip.itemCount) clip.getItemAt(index).uri?.let { addresses += it.toString() }
        }
        // `*/*` says nothing: what a thing is, is asked of its own address then.
        val type = intent.type?.takeIf { it.isNotEmpty() && !it.contains('*') }
        return RawShare(
            // Styled — as a browser or a mail app hands text over — it is no `String`, and asked
            // for one, nothing comes back: it is asked for as it may come.
            subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString(),
            text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
            streams = addresses.map { SharedStream(uri = it, mimeType = type) },
        )
    }

    @Suppress("DEPRECATION")
    private fun streams(intent: Intent): List<Uri> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                ?: listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        }
        return intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            ?: listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
    }

    /**
     * What a `content://` address says of its file: its name, its size, its type — and, once opened,
     * where it really leads. None of it is trusted further than core checks it. Asked of what sent
     * it, and only for as long as the reading is wanted ([asked]); core asks only of what may still
     * go on.
     */
    suspend fun describe(resolver: ContentResolver, stream: SharedStream): SharedStream {
        val uri = Uri.parse(stream.uri)
        if (!uri.scheme.equals("content", ignoreCase = true)) return stream
        var name: String? = null
        var size: Long? = null
        reading {
            asked { signal -> resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, signal) }?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameColumn >= 0 && !cursor.isNull(nameColumn)) name = cursor.getString(nameColumn)
                    val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) size = cursor.getLong(sizeColumn)
                }
            }
        }
        return stream.copy(
            displayName = stream.displayName ?: name,
            mimeType = stream.mimeType ?: runCatching { resolver.getType(uri) }.getOrNull(),
            sizeBytes = size,
            realPath = realPathOf(resolver, uri),
        )
    }

    /**
     * Where the address leads once it is opened. A `content://` address does not say, and what is
     * read is the file the descriptor stands for — so it is the descriptor's own path that tells.
     * Null when that cannot be read.
     */
    suspend fun realPathOf(resolver: ContentResolver, uri: Uri): String? = reading {
        asked { signal -> resolver.openFileDescriptor(uri, "r", signal) }?.use { descriptor ->
            runCatching { Os.readlink("/proc/self/fd/${descriptor.fd}") }.getOrNull()
        }
    }

    /**
     * Asks what sent it, on the threads made for waiting, and stops asking when the reading is no
     * longer wanted — the sheet was dismissed, or covered by the app lock. What sent it is told so
     * through the signal: a call it is holding open ends there, and the next file is not asked for
     * after it.
     */
    private suspend fun <T> asked(ofWhatSentIt: (CancellationSignal) -> T): T = coroutineScope {
        val signal = CancellationSignal()
        val whileWanted = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                signal.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) { ofWhatSentIt(signal) }
        } finally {
            whileWanted.cancel()
        }
    }

    /**
     * The file's bytes, or why not. Nothing past [room] is read — one byte more, to know there
     * is more — and a file that holds more than that is said to be [over]: too large where what
     * one file may be is what it passed, one of too many where it is what the share has left.
     */
    suspend fun read(
        resolver: ContentResolver,
        stream: SharedStream,
        limits: ShareLimits,
        room: Long = limits.maxFileBytes,
        over: ShareRejectionProblem = ShareRejectionProblem.TOO_LARGE,
    ): StreamRead = readOpenedBy(stream, limits, room, over) {
        asked { signal -> resolver.openAssetFileDescriptor(Uri.parse(stream.uri), "r", signal)?.createInputStream() }
    }

    /**
     * [open]'s stream read within [room]. A file that would not open — whose opening threw, as
     * one that answered nothing — is unreadable; so is one whose reading threw: the pipe closed, or
     * the file went away between the asking and the reading. Either is one file's to answer for, and
     * the rest of the share is read on. An opening given up is not that: the reading is no longer
     * wanted, and it goes as it came.
     *
     * A reading that is no longer wanted ends where it is, though the stream holds it: the stream is
     * closed as the reading is given up, which lets the read off, and between one read and the next
     * it is asked whether it is still wanted.
     */
    internal suspend fun readOpenedBy(
        stream: SharedStream,
        limits: ShareLimits,
        room: Long,
        over: ShareRejectionProblem,
        open: suspend () -> InputStream?,
    ): StreamRead = coroutineScope {
        val input = try {
            open()
        } catch (err: CancellationException) {
            throw err
        } catch (_: Exception) {
            null
        }
        if (input == null) return@coroutineScope StreamRead.Failed(stream, ShareRejectionProblem.UNREADABLE)
        val untilNotWanted = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                runCatching { input.close() }
            }
        }
        val read = try {
            withContext(Dispatchers.IO) { readOpened(stream, limits, input, room, over) { coroutineContext.ensureActive() } }
        } catch (err: Exception) {
            // A reading given up goes as it came; anything else is one file that could not be read —
            // not the whole share.
            currentCoroutineContext().ensureActive()
            StreamRead.Failed(stream, ShareRejectionProblem.UNREADABLE)
        } finally {
            untilNotWanted.cancel()
        }
        // A scope given up throws as it ends, were its block to come back with a file read whole: nothing
        // read up to where the reading was given up is returned.
        read
    }

    /** [ofIt] as far as it goes, and null where it throws — but a reading given up goes through: it is no failure to read. */
    private suspend inline fun <T> reading(ofIt: () -> T): T? = try {
        ofIt()
    } catch (err: CancellationException) {
        throw err
    } catch (_: Exception) {
        null
    }

    /**
     * What came of an opened file: its bytes, or why not. A file that would not open is unreadable —
     * nothing of it was read; one that holds more than [room] is [over], and nothing past the room
     * is read. [ensureWanted] is asked before each read, and ends the reading by throwing.
     */
    internal fun readOpened(
        stream: SharedStream,
        limits: ShareLimits,
        input: InputStream?,
        room: Long = limits.maxFileBytes,
        over: ShareRejectionProblem = ShareRejectionProblem.TOO_LARGE,
        ensureWanted: () -> Unit = {},
    ): StreamRead {
        if (input == null) return StreamRead.Failed(stream, ShareRejectionProblem.UNREADABLE)
        return input.use { readUpTo(it, room, ensureWanted) }
            ?.let { StreamRead.Read(stream, it) }
            ?: StreamRead.Failed(stream, over)
    }

    /**
     * The stream's bytes; null when it holds more than [cap]. Of what is over the cap one byte is
     * read, to know there is more, and no further: what comes after is not this app's to hold.
     */
    private fun readUpTo(input: InputStream, cap: Long, ensureWanted: () -> Unit): ByteArray? {
        val output = ByteArrayOutputStream()
        val chunk = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            ensureWanted()
            val wanted = minOf(chunk.size.toLong(), cap - total + 1).toInt()
            val read = input.read(chunk, 0, wanted)
            if (read < 0) break
            total += read
            if (total > cap) return null
            output.write(chunk, 0, read)
        }
        return output.toByteArray()
    }

    /**
     * This app's own storage, each way the device spells it: the directory and its device-protected
     * twin, and the `/data/data` name of the first.
     */
    fun privateDirectories(context: Context): List<String> = listOf(
        context.dataDir,
        context.createDeviceProtectedStorageContext().dataDir,
        File("/data/data/${context.packageName}"),
    ).mapNotNull { directory -> runCatching { directory.canonicalPath }.getOrNull() }
}
