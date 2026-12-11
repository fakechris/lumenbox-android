package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * An opening that may be made only where the person was told it goes (`INV-2901`, as a share to an
 * agent is): the caller decides on the mode the opening would be made by — the one reading of it,
 * under the coordinator's lock — and an opening not accepted there is not made at all. Not on a mode
 * read before the lock: one learned meanwhile would have the opening go where it was not said to.
 */
class ConversationOpeningAcceptanceTest {
    private val root = Files.createTempDirectory("lumenbox-conversation-opening-accepted").toFile()
    private val store = InstallationStore(InMemoryKeyStoreVault(), File(root, "store"))

    init {
        store.addConnection(
            InstallationConnection(
                id = "org",
                connId = "c",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Share Corp",
                serverOriginOrRelayUrl = "https://share.lumenbox.example",
            ),
        )
    }

    /** With nothing behind it — as the share sheet has it — and one thing learned: a conversation opened here goes to the agent's own. */
    private fun openingIntoTheAgentsOwn(): LightManagementCoordinator = LightManagementCoordinator(connectionId = "org", store = store, transportProvider = { null }).also {
        store.openOfflineStore("org").put("conversationCreationSupport", "supported", byteArrayOf(2))
    }

    @AfterEach
    fun removeRoot() {
        root.deleteRecursively()
    }

    @Test
    fun `an opening not accepted for where the installation would make it is not made, and nothing waits`() = runTest {
        val light = openingIntoTheAgentsOwn()
        assertEquals(ConversationStartMode.SEND_TO_AGENT, light.conversationStartMode())

        val notMade = runCatching { light.createConversation(primaryAgentId = "ada", initialText = "Hello", openingIsAccepted = { false }) }.exceptionOrNull()

        assertTrue(notMade is ConversationOpeningNotAccepted, "refused on the mode it would act on")
        assertEquals(0, light.pendingCreateConversationCount(), "and nothing was written: no record for the worker to open a conversation by")

        // Asked of the mode the opening would be made by, and asked once.
        val modes = mutableListOf<ConversationStartMode>()
        runCatching { light.createConversation(primaryAgentId = "ada", initialText = "Hello", openingIsAccepted = { modes += it; false }) }
        assertEquals(listOf(ConversationStartMode.SEND_TO_AGENT), modes)
    }

    @Test
    fun `an opening accepted for where it goes waits its turn, as any does`() = runTest {
        val light = openingIntoTheAgentsOwn()

        val notDelivered = runCatching { light.createConversation(primaryAgentId = "ada", initialText = "Hello", openingIsAccepted = { true }) }.exceptionOrNull()

        assertTrue(notDelivered is ConversationCreationUndelivered, "nothing answers here, so it waits")
        assertEquals(1, light.pendingCreateConversationCount())
    }

    @Test
    fun `where nothing is known of how a conversation is opened, nothing is opened and the caller is not asked`() = runTest {
        val light = LightManagementCoordinator(connectionId = "org", store = store, transportProvider = { null })
        val asked = mutableListOf<ConversationStartMode>()

        val failed = runCatching { light.createConversation(primaryAgentId = "ada", initialText = "Hello", openingIsAccepted = { asked += it; true }) }.exceptionOrNull()

        assertTrue(failed is ConversationCreationUnavailable)
        assertEquals(0, light.pendingCreateConversationCount())
        assertTrue(asked.isEmpty(), "there is no mode to decide on")
    }
}
