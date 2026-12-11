package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A message is put in the outbox whole or not at all (`INV-2276`): its files, its record, and its
 * line in the conversation's cache. The store changes what it holds in memory before it writes a
 * table out, so a putting in that stops halfway leaves what went in before readable from the cache.
 */
class StagedMessageTakenBackTest {
    private class Phone {
        val root = Files.createTempDirectory("lumenbox-staged-taken-back").toFile()
        val store = InstallationStore(InMemoryKeyStoreVault(), File(root, "store"))
        val coordinator = ConversationAndBoardCoordinator(connectionId = "org", store = store, transportProvider = { null })

        init {
            store.addConnection(
                InstallationConnection(
                    id = "org",
                    connId = "c",
                    kind = InstallationConnection.Kind.ORGANISATION,
                    displayName = "Staging Corp",
                    serverOriginOrRelayUrl = "https://staging.lumenbox.example",
                ),
            )
        }

        /** The file the store writes a table through before moving it over the live one. */
        fun writtenThrough(table: String): File = File(root, "store/org/$table.bin.tmp")
    }

    private val phones = mutableListOf<Phone>()

    private fun phone(): Phone = Phone().also { phones += it }

    @AfterEach
    fun tearDown() {
        phones.forEach { it.root.deleteRecursively() }
    }

    @Test
    fun `a message whose putting in stopped halfway is not left in its conversation's cache`() = runTest {
        val phone = phone()
        val coordinator = phone.coordinator
        // A message already waiting in the conversation, put in while the phone took writes.
        coordinator.sendMessageWithAttachments("conv_1", "Already there")
        // Now the conversation's cache alone will not take a write: the file the store writes it
        // through is a directory.
        val inTheWay = phone.writtenThrough("conversationMessages")
        assertTrue(inTheWay.mkdirs(), "this test needs the offline store's directory to be there")
        val file = LocalUploadAttachment(localId = "loc_report", fileName = "report.pdf", mimeType = "application/pdf", bytes = ByteArray(8) { 1 })

        val stopped = runCatching { coordinator.sendMessageWithAttachments("conv_1", "Look at this", listOf(file)) }.exceptionOrNull()

        assertNotNull(stopped, "the putting in did not go through")
        // Read while the phone still refuses that write: what the store holds is what the cache gives.
        assertEquals(listOf("Already there"), coordinator.readCachedMessages("conv_1").map { it.text }, "the message that did not go all the way is not left in the conversation's cache; the other one is")
        assertEquals(1, coordinator.pendingPromptCount(), "and its record waits no more")
        assertTrue(phone.store.openOfflineStore("org").rowKeys("stagedUploadBlobs").isEmpty(), "nor its files")

        // The phone takes writes again, and the conversation is written to: nothing of it is carried along.
        assertTrue(inTheWay.delete())
        coordinator.sendMessageWithAttachments("conv_1", "Later")
        assertEquals(listOf("Already there", "Later"), coordinator.readCachedMessages("conv_1").map { it.text }, "a later write does not make a waiting message of what was not put in")
    }
}
