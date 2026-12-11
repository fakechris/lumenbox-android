package com.lumenopen.lumenbox.app.share

import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import com.lumenopen.lumenbox.share.ShareDraft
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The sheet looking again (`INV-2276`): the places as they are now, for a share that was read
 * already — the send found the place picked to be one the other members can read, which the sheet
 * had not said. What was shared is not read again, and nothing here asks the server: what the
 * app, or the outbox's worker, put in the cache while the sheet was up is what is read.
 */
class ShareIntakeSessionTest {
    private class Phone {
        val root = Files.createTempDirectory("lumenbox-share-look-again").toFile()
        val store = InstallationStore(InMemoryKeyStoreVault(), File(root, "store"))
        val draft = ShareDraft(text = "https://example.com/a-report", attachments = emptyList(), rejections = emptyList())
        val placesCached = ShareTargets.of(agents = listOf(AgentDesktopSummary(id = "ada", name = "Ada")), conversations = emptyList(), isOrganisation = true)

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
    }

    private val phones = mutableListOf<Phone>()

    private fun phone(): Phone = Phone().also { phones += it }

    @AfterEach
    fun tearDown() {
        phones.forEach { it.root.deleteRecursively() }
    }

    @Test
    fun `looking again reads the places as they are now, and keeps what was shared`() = runBlocking {
        val phone = phone()
        val asTheInstallationAnswers = ApiTransport { req ->
            when {
                req.path.startsWith("/api/v1/agents?") -> """{"items":[{"id":"ada","name":"Ada","title":"engineer","boxId":"box_1","boxName":"Home","teams":[],"status":"idle","isHome":false,"hasDesktop":true}]}"""
                req.method == "GET" && req.path.startsWith("/api/v1/conversations?") ->
                    """{"items":[{"id":"main-for-ada","agentId":"ada","agentName":"Ada","kind":"main","title":"Ada","running":false,"canWrite":true,"updatedAt":"2026-12-09T11:00:00Z"}]}"""
                else -> error("nothing else is asked: ${req.method} ${req.path}")
            }.let { TransportResponse(200, body = it.toByteArray(StandardCharsets.UTF_8)) }
        }
        // What this phone had when the sheet was made: the agent, and no conversation of its own.
        val light = LightManagementCoordinator(connectionId = "org", store = phone.store, transportProvider = { asTheInstallationAnswers })
        light.refreshAgents()
        val before = ShareStage.Ready(
            connectionId = "org",
            targets = ShareTargets.of(agents = light.readCachedAgents(), conversations = emptyList(), isOrganisation = true),
            draft = phone.draft,
        )
        val there = ShareIntakeSession.places(phone.store) as ShareIntakeSession.Places.There
        assertEquals("org", there.connectionId, "where a share may go: from the installation the person is on")
        assertEquals(listOf("ada"), there.targets.agents.map { it.id })
        assertEquals(before.targets, there.targets)
        assertFalse(before.targets.agents.single().seenByOtherMembers, "nothing was said of other members when the sheet was made")
        // While the sheet is up, the app — or the outbox's worker — reads the installation again.
        ConversationAndBoardCoordinator(connectionId = "org", store = phone.store, transportProvider = { asTheInstallationAnswers }).refreshConversations()

        val after = ShareIntakeSession.lookAgain(phone.store, before)

        assertEquals("org", after.connectionId, "the same installation")
        assertTrue(after.targets.agents.single().seenByOtherMembers, "said of the agent now, as the send would have it")
        assertEquals(listOf("main-for-ada"), after.targets.conversations.map { it.id }, "and its conversation is among the places")
        assertSame(before.draft, after.draft, "what was shared is not read again")
    }

    @Test
    fun `nowhere new to say, the places stay as the sheet had them`() = runBlocking {
        val phone = phone()
        val before = ShareStage.Ready(connectionId = "org", targets = phone.placesCached, draft = phone.draft)
        // The installation's cache will not be read: a row that is not what it should be.
        phone.store.openOfflineStore("org").putText("conversationsSnapshot", "items", "not a list of conversations")

        val after = ShareIntakeSession.lookAgain(phone.store, before)

        assertSame(before.targets, after.targets, "neither a crash nor a list emptied: the send is refused for as long as the places are wrong")
        assertSame(before.draft, after.draft)

        // And the installation gone from this phone.
        val gone = ShareIntakeSession.lookAgain(phone.store, ShareStage.Ready(connectionId = "gone", targets = phone.placesCached, draft = phone.draft))
        assertSame(phone.placesCached, gone.targets, "the same: nowhere new to say")
        assertEquals("gone", gone.connectionId)
    }

    @Test
    fun `a sheet of an installation the person has switched away from looks again at that installation`() = runBlocking {
        val phone = phone()
        // Another installation on this phone, which the person is on now. The sheet was made for the
        // organisation, and its share was read for it.
        phone.store.addConnection(
            InstallationConnection(
                id = "mac",
                connId = "c_mac",
                kind = InstallationConnection.Kind.PERSONAL_MAC,
                displayName = "My Mac",
                serverOriginOrRelayUrl = "https://mac.lumenbox.example",
            ),
        )
        phone.store.selectActiveInstallation("mac")
        val asTheInstallationAnswers = ApiTransport { req ->
            when {
                req.path.startsWith("/api/v1/agents?") -> """{"items":[{"id":"ada","name":"Ada","title":"engineer","boxId":"box_1","boxName":"Home","teams":[],"status":"idle","isHome":false,"hasDesktop":true}]}"""
                req.method == "GET" && req.path.startsWith("/api/v1/conversations?") ->
                    """{"items":[{"id":"main-for-ada","agentId":"ada","agentName":"Ada","kind":"main","title":"Ada","running":false,"canWrite":true,"updatedAt":"2026-12-09T11:00:00Z"}]}"""
                else -> error("nothing else is asked: ${req.method} ${req.path}")
            }.let { TransportResponse(200, body = it.toByteArray(StandardCharsets.UTF_8)) }
        }
        val light = LightManagementCoordinator(connectionId = "org", store = phone.store, transportProvider = { asTheInstallationAnswers })
        light.refreshAgents()
        val before = ShareStage.Ready(
            connectionId = "org",
            targets = ShareTargets.of(agents = light.readCachedAgents(), conversations = emptyList(), isOrganisation = true),
            draft = phone.draft,
        )
        assertFalse(before.targets.agents.single().seenByOtherMembers)
        // While the sheet is up, the app — or the outbox's worker — reads the organisation's directory again.
        ConversationAndBoardCoordinator(connectionId = "org", store = phone.store, transportProvider = { asTheInstallationAnswers }).refreshConversations()

        val after = ShareIntakeSession.lookAgain(phone.store, before)

        assertEquals("org", after.connectionId)
        assertTrue(after.targets.agents.single().seenByOtherMembers, "said of the agent now, as the send would have it — though the person is on another installation")
        assertEquals(listOf("main-for-ada"), after.targets.conversations.map { it.id })
    }

    @Test
    fun `a cache that will not be read is not said as a phone with nothing on it`() {
        val phone = phone()
        // This phone has an installation. What it has of the installation will not be read: a row
        // that is not what it should be.
        phone.store.openOfflineStore("org").putText("conversationsSnapshot", "items", "not a list of conversations")

        assertEquals(ShareIntakeSession.Places.NotRead, ShareIntakeSession.places(phone.store), "that is said as what it is: it may well be read on asking again")

        val bare = InstallationStore(InMemoryKeyStoreVault(), File(phone.root, "bare"))
        assertEquals(ShareIntakeSession.Places.NoInstallation, ShareIntakeSession.places(bare), "a phone with nothing on it is said that, and only that")
    }
}
