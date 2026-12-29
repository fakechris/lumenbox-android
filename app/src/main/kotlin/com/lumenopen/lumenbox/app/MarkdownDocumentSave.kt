package com.lumenopen.lumenbox.app

import android.app.Application
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class MarkdownDocumentSave(
    private val app: Application,
    private val state: SavedStateHandle,
) : AndroidViewModel(app) {
    private val staging = File(app.cacheDir, "markdown-saves")
    var busy by mutableStateOf(state.get<String>(PENDING) != null)
        private set

    fun start(name: String, source: String, launchPicker: (String) -> Unit) {
        if (busy) return
        busy = true
        val draft = File(staging, UUID.randomUUID().toString())
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    staging.mkdirs()
                    staging.listFiles()?.forEach {
                        if (it.lastModified() < System.currentTimeMillis() - 86_400_000L) it.delete()
                    }
                    draft.writeBytes(source.encodeToByteArray())
                }
                // Only the private staging filename belongs in saved instance state.
                state[PENDING] = draft.name
                launchPicker(name)
            } catch (err: CancellationException) {
                discard(draft)
                throw err
            } catch (_: Exception) {
                discard(draft)
                notify(R.string.board_save_failed)
            }
        }
    }

    fun onDocument(uri: Uri?) {
        val draft = state.get<String>(PENDING)?.let { File(staging, it) } ?: return
        state.remove<String>(PENDING)
        viewModelScope.launch {
            try {
                if (uri != null) {
                    withContext(Dispatchers.IO) {
                        draft.inputStream().use { input ->
                            checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use(input::copyTo)
                        }
                    }
                    notify(R.string.board_file_saved)
                }
            } catch (err: CancellationException) {
                throw err
            } catch (_: Exception) {
                notify(R.string.board_save_failed)
            } finally {
                discard(draft)
            }
        }
    }

    private fun discard(draft: File) {
        draft.delete()
        state.remove<String>(PENDING)
        busy = false
    }

    private fun notify(message: Int) = Toast.makeText(app, message, Toast.LENGTH_SHORT).show()

    private companion object {
        const val PENDING = "pending-markdown-save"
    }
}
