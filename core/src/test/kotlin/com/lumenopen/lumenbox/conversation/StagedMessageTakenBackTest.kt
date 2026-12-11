package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.nio.charset.StandardCharsets
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A message is put in the outbox whole or not at all (`INV-2276`): its files, its record, and its
 * line in the conversation's cache. A putting in that stops halfway leaves what went in before it —
 * the files, the line in the conversation's cache — to be taken back.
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
    fun `a message's record is put in only once the message is among its conversation's`() = runTest {
        val phone = phone()
        val coordinator = phone.coordinator
        // Now the conversation's cache alone will not take a write.
        val inTheWay = phone.writtenThrough("conversationMessages")
        assertTrue(inTheWay.mkdirs(), "this test needs the offline store's directory to be there")
        val file = LocalUploadAttachment(localId = "loc_report", fileName = "report.pdf", mimeType = "application/pdf", bytes = ByteArray(8) { 1 })

        val stopped = runCatching { coordinator.sendMessageWithAttachments("conv_1", "Look at this", listOf(file)) }.exceptionOrNull()

        assertNotNull(stopped, "the putting in did not go through")
        // The outbox's worker goes by the table of records: it was not written to at all, so there
        // was nothing it could have carried before the putting in stopped.
        assertFalse(File(phone.root, "store/org/stagedPromptBundles.bin").exists(), "the table of waiting records was not written to")
        assertTrue(inTheWay.delete())
        assertEquals(0, coordinator.pendingPromptCount())
        assertTrue(phone.store.openOfflineStore("org").rowKeys("stagedUploadBlobs").isEmpty(), "and the file is gone")
    }

    @Test
    fun `a message that is already waiting is not written over, nor taken away when the writing stops`() = runTest {
        val phone = phone()
        val coordinator = phone.coordinator
        coordinator.sendMessageWithAttachments("conv_1", "First words", explicitClientMessageId = "cmsg_twice")
        // The phone refuses the first file of the second writing: nothing of it was saved.
        val inTheWay = phone.writtenThrough("stagedUploadBlobs")
        assertTrue(inTheWay.mkdirs(), "this test needs the offline store's directory to be there")
        val file = LocalUploadAttachment(localId = "loc_report", fileName = "report.pdf", mimeType = "application/pdf", bytes = ByteArray(8) { 1 })

        val stopped = runCatching {
            coordinator.sendMessageWithAttachments("conv_1", "Second words", listOf(file), explicitClientMessageId = "cmsg_twice")
        }.exceptionOrNull()

        assertNotNull(stopped, "the second putting in did not go through")
        assertTrue(inTheWay.delete())
        assertEquals(listOf("First words"), coordinator.readCachedMessages("conv_1").map { it.text }, "the message that was waiting still waits, as it was")
        assertEquals(1, coordinator.pendingPromptCount(), "under its own record")
    }

    @Test
    fun `a message whose record the phone will not take is not left for the worker to find`() = runTest {
        val phone = phone()
        val asked = mutableListOf<String>()
        val asTheInstallationAnswers = ApiTransport { req ->
            asked += "${req.method} ${req.path}"
            TransportResponse(500, body = "{}".toByteArray(StandardCharsets.UTF_8))
        }
        val coordinator = ConversationAndBoardCoordinator(connectionId = "org", store = phone.store, transportProvider = { asTheInstallationAnswers })
        // The files and the conversation's cache take writes; the table of records does not.
        val inTheWay = phone.writtenThrough("stagedPromptBundles")
        assertTrue(inTheWay.mkdirs(), "this test needs the offline store's directory to be there")
        val file = LocalUploadAttachment(localId = "loc_report", fileName = "report.pdf", mimeType = "application/pdf", bytes = ByteArray(8) { 1 })

        val stopped = runCatching { coordinator.sendMessageWithAttachments("conv_1", "Look at this", listOf(file)) }.exceptionOrNull()

        assertNotNull(stopped, "the putting in did not go through")
        // The outbox's worker comes before the phone takes writes again, and goes by the table of records.
        coordinator.flushPendingConversationsQueue()
        assertTrue(asked.isEmpty(), "it has nothing to carry: the store held nothing of this message's record at any point")
        assertEquals(emptyList<String>(), coordinator.readCachedMessages("conv_1").map { it.text }, "the message's line is not left in the conversation's cache")
        assertEquals(0, coordinator.pendingPromptCount(), "nor a record")
        assertTrue(phone.store.openOfflineStore("org").rowKeys("stagedUploadBlobs").isEmpty(), "nor its files")
        assertTrue(inTheWay.delete())
    }

    @Test
    fun `a message that reached the conversation already is not taken back, though it answers to the same id`() = runTest {
        val phone = phone()
        val coordinator = phone.coordinator
        val offline = phone.store.openOfflineStore("org")
        // A try after a failure is the first — under the id the failed try had. What reached the
        // conversation under that id is one of the conversation's own, not one waiting.
        val reached = CommittedMessage(
            id = "m_reached",
            conversationId = "conv_1",
            clientMessageId = "cmsg_twice",
            role = OpenEnum.Known(MessageRole.USER, "user"),
            text = "Went through",
            createdAt = "2026-12-10T12:00:00Z",
        )
        offline.putJson("conversationMessages", "conv_1", ListSerializer(CommittedMessage.serializer()), listOf(reached))

        ConversationAndBoardCoordinator.takeBackStaged(offline, "conv_1", "cmsg_twice", emptyList())

        assertEquals(listOf(reached), coordinator.readCachedMessages("conv_1"), "the conversation keeps what reached it")
    }

    @Test
    fun `taking a message back takes its record, its files and its line in the cache, and nothing of the conversation's else`() = runTest {
        val phone = phone()
        val coordinator = phone.coordinator
        coordinator.sendMessageWithAttachments("conv_1", "Already there")
        val file = LocalUploadAttachment(localId = "loc_report", fileName = "report.pdf", mimeType = "application/pdf", bytes = ByteArray(8) { 1 })
        val taken = coordinator.sendMessageWithAttachments("conv_1", "Look at this", listOf(file))

        ConversationAndBoardCoordinator.takeBackStaged(phone.store.openOfflineStore("org"), "conv_1", requireNotNull(taken.clientMessageId), listOf("loc_report"))

        assertEquals(listOf("Already there"), coordinator.readCachedMessages("conv_1").map { it.text }, "its line is gone from the conversation's cache, and the other message's is not")
        assertEquals(1, coordinator.pendingPromptCount(), "its record waits no more; the other one's does")
        assertTrue(phone.store.openOfflineStore("org").rowKeys("stagedUploadBlobs").isEmpty(), "and its files are gone")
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
