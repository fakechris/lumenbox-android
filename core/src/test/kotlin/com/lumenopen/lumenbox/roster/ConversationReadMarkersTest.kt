package com.lumenopen.lumenbox.roster

import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/** When the person last opened each conversation (INV-2760), kept in the installation's encrypted store. */
class ConversationReadMarkersTest {
    /** A store with two installations registered: an installation's encrypted store opens only for one that is. */
    /** A store over `dir`'s database under `vault`'s key: called twice it is the same installation's store, opened anew. */
    private fun store(dir: File, vault: InMemoryKeyStoreVault): InstallationStore = InstallationStore(vault, File(dir, "store")).also { store ->
        for (id in listOf("c1", "c2")) {
            store.addConnection(
                InstallationConnection(
                    id = id,
                    connId = "conn-$id",
                    kind = InstallationConnection.Kind.ORGANISATION,
                    displayName = id,
                    serverOriginOrRelayUrl = "https://$id.lumenbox.example",
                ),
            )
        }
    }

    @Test
    fun `an opened conversation is remembered as it was, and still is after the store is opened again`() {
        val dir = Files.createTempDirectory("lumenbox-read-markers").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = store(dir, vault)
            val markers = ConversationReadMarkers { store.openOfflineStore("c1") }

            assertEquals(emptyMap<String, String>(), markers.lastOpened())
            markers.opened("c1", "2026-12-07T10:00:00Z")
            markers.opened("c2", "2026-12-07T11:00:00Z")
            markers.opened("c1", "2026-12-07T12:00:00Z")

            assertEquals(mapOf("c1" to "2026-12-07T12:00:00Z", "c2" to "2026-12-07T11:00:00Z"), markers.lastOpened())
            // A store opened anew on the same directory, as after a restart: the record is on disk,
            // not only in the store that wrote it.
            val reopened = store(dir, vault)
            assertEquals(mapOf("c1" to "2026-12-07T12:00:00Z", "c2" to "2026-12-07T11:00:00Z"), ConversationReadMarkers { reopened.openOfflineStore("c1") }.lastOpened())
            // Another installation has its own record.
            assertEquals(emptyMap<String, String>(), ConversationReadMarkers { store.openOfflineStore("c2") }.lastOpened())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a conversation with no time to remember is not remembered`() {
        val dir = Files.createTempDirectory("lumenbox-read-markers").toFile()
        try {
            val store = store(dir, InMemoryKeyStoreVault())
            val markers = ConversationReadMarkers { store.openOfflineStore("c1") }

            markers.opened("c1", null)
            markers.opened("c2", " ")

            assertEquals(emptyMap<String, String>(), markers.lastOpened())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a record that cannot be read is no record`() {
        val dir = Files.createTempDirectory("lumenbox-read-markers").toFile()
        try {
            val store = store(dir, InMemoryKeyStoreVault())
            store.openOfflineStore("c1").putText("conversationReadMarkers", "lastOpened", "{not a record")

            assertEquals(emptyMap<String, String>(), ConversationReadMarkers { store.openOfflineStore("c1") }.lastOpened())
        } finally {
            dir.deleteRecursively()
        }
    }
}
