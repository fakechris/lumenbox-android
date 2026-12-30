package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationPresence
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.KeyStoreVault
import com.lumenopen.lumenbox.storage.NeedsYouProjection
import java.io.IOException
import java.nio.file.Path
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class InstallationReadFailureTest {
    @TempDir lateinit var directory: Path

    @Test
    fun anOfflineStoreReadErrorIsNotAnEmptyStoreAndCanBeRetried() {
        var blocked = false
        val backingVault = InMemoryKeyStoreVault()
        val vault = object : KeyStoreVault by backingVault {
            override fun read(namespace: String, key: String): ByteArray? {
                if (key == "dbKey" && blocked) throw IOException()
                return backingVault.read(namespace, key)
            }
        }
        val store = InstallationStore(vault, directory.toFile())
        store.addConnection(InstallationConnection("org", "conn", kind, "Office", "https://office.example"))
        blocked = true
        assertFalse(canOpenOfflineData(store, "org"))
        blocked = false
        assertTrue(canOpenOfflineData(store, "org"))
    }

    @Test
    fun aRefusedBackgroundReadIsExcludedUntilTheRetrySucceeds() = runBlocking {
        fun projection(id: String) = NeedsYouProjection(id, id, kind, 5, InstallationPresence.OnlineDirect)
        val projections = listOf(projection("active"), projection("other"))
        val refused = refreshOtherInstallationInboxes(projections, "active") {
            assertEquals("other", it.installationId)
            throw IllegalStateException("An HTTP refusal")
        }
        assertEquals(setOf("other"), refused)
        assertTrue(refreshOtherInstallationInboxes(projections, "active") { true }.isEmpty())
    }

    @Test
    fun theOthersAreReadAgainAfterEveryPauseForAsLongAsTheAppIsShown() = runBlocking {
        var reads = 0
        var pauses = 0
        val shown = launch(start = CoroutineStart.UNDISPATCHED) {
            readOthersWhileShown(others = true, pause = { if (++pauses == 3) awaitCancellation() }) { reads += 1 }
        }
        assertEquals(3, reads)
        shown.cancelAndJoin()
        assertEquals(3, reads)
    }

    @Test
    fun withNoOtherInstallationThereIsOneReadAndNoWaiting() = runBlocking {
        var reads = 0
        readOthersWhileShown(others = false, pause = { error("nothing to wait for") }) { reads += 1 }
        assertEquals(1, reads)
    }

    private val kind = InstallationConnection.Kind.ORGANISATION
}
