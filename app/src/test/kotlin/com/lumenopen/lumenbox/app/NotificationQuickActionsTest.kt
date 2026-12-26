package com.lumenopen.lumenbox.app

import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.InboxApproval
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.push.NotificationQuickAction
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.KeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.OffsetDateTime

/**
 * "Allow once" on a notification, carried out on this phone (`INV-2276`). The coordinators are the
 * real ones; nothing is behind them — as nothing is when a notification is tapped — so the
 * decision goes into the outbox, and the outbox is set going by the caller.
 */
class NotificationQuickActionsTest {
    private val root = Files.createTempDirectory("lumenbox-quick-action").toFile()
    private val store = InstallationStore(InMemoryKeyStoreVault(), File(root, "store"))
    private val connection = InstallationConnection(
        id = "org-q",
        connId = "c_q",
        kind = InstallationConnection.Kind.ORGANISATION,
        displayName = "Quick Corp",
        serverOriginOrRelayUrl = "https://quick.lumenbox.example",
    )
    private val action = NotificationQuickAction(connectionId = "org-q", itemId = "approval:ap-1", canDeny = true)

    init {
        store.addConnection(connection)
    }

    @AfterEach
    fun removeRoot() {
        root.deleteRecursively()
    }

    private fun approval(stepUpRequired: Boolean, actions: List<String> = listOf("allow", "deny")) = InboxItem(
        id = "approval:ap-1",
        kind = "approval",
        title = "Allow git push to origin",
        detail = "Allow git push to origin",
        decision = true,
        actions = actions,
        stepUpRequired = stepUpRequired,
        agentName = "Nova",
        approval = InboxApproval(
            id = "ap-1",
            description = "git push origin main, in ~/app",
            scopes = listOf("once", "session"),
            requestedAt = OffsetDateTime.parse("2026-11-28T10:00:00Z"),
            action = "git push",
            why = "Shipping the fix",
            tier = if (stepUpRequired) "reach" else "self",
        ),
    )

    /** The installation's inbox as the server sends it, over a transport that answers with it. */
    private fun inboxOf(vararg items: InboxItem) = ApiTransport { req ->
        TransportResponse(
            statusCode = 200,
            body = LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(items = items.toList()))
                .toByteArray(StandardCharsets.UTF_8),
        )
    }

    private suspend fun cached(vararg items: InboxItem) {
        NeedsYouInboxCoordinator(connectionId = "org-q", store = store, transportProvider = { inboxOf(*items) }).refreshInbox()
    }

    private fun cards(): List<String> = NeedsYouInboxCoordinator.readCachedItemsOf(store, "org-q").map { it.id }

    @Test
    fun `deny checks the current offer and queues a refusal rather than an allow`() = runBlocking {
        cached(approval(false, listOf("allow")))
        assertEquals(NotificationQuickActions.Outcome.NEEDS_THE_APP,
            NotificationQuickActions.decide(store, action, deny = true) { error("not offered") })
        cached(approval(false))
        assertEquals(NotificationQuickActions.Outcome.ANSWERED,
            NotificationQuickActions.decide(store, action, deny = true) { true })
        val queued = store.openOfflineStore("org-q").pendingOutboundActions().single()
        assertEquals("""{"decision":"deny"}""", queued.payloadJson)
    }

    private fun queued(): List<String> = store.openOfflineStore("org-q").pendingOutboundActions().map { it.kind }

    @Test
    fun `allow once puts the approval in the outbox, takes the card off this phone, and sets the outbox going`() = runBlocking {
        cached(approval(stepUpRequired = false))
        val setGoing = mutableListOf<String>()

        val outcome = NotificationQuickActions.decide(store, action, setOutboxGoing = { setGoing += it; true })

        assertEquals(NotificationQuickActions.Outcome.ANSWERED, outcome)
        assertEquals(listOf("org-q"), setGoing, "the outbox goes for the installation the card is on")
        val queued = store.openOfflineStore("org-q").pendingOutboundActions().single()
        assertEquals("tool_approval", queued.kind)
        assertEquals("/api/v1/approvals/ap-1", queued.path)
        assertEquals(emptyList<String>(), cards(), "not left on this phone as something to answer again")
    }

    @Test
    fun `allow once saved where WorkManager would not take the outbox is said so, and not as going`() = runBlocking {
        cached(approval(stepUpRequired = false))
        val setGoing = mutableListOf<String>()

        val outcome = NotificationQuickActions.decide(store, action, setOutboxGoing = { setGoing += it; false })

        assertEquals(NotificationQuickActions.Outcome.SAVED_NOT_CARRIED, outcome, "the tap was not lost, and nothing is set to carry it: said as neither allowed-and-going nor not done")
        assertEquals(listOf("org-q"), setGoing, "asked of the installation the card is on")
        assertEquals(listOf("tool_approval"), queued(), "the approval is in the outbox")
        assertEquals(emptyList<String>(), cards(), "and off this phone as answered, all the same")
    }

    @Test
    fun `a card that came to need a proof is left for the app`() = runBlocking {
        cached(approval(stepUpRequired = true))
        var setGoing = 0

        val outcome = NotificationQuickActions.decide(store, action, setOutboxGoing = { setGoing++; true })

        assertEquals(NotificationQuickActions.Outcome.NEEDS_THE_APP, outcome)
        assertEquals(0, setGoing)
        assertEquals(emptyList<String>(), queued(), "nothing is sent without a proof")
        assertEquals(listOf("approval:ap-1"), cards(), "and the card stays to be answered in the app")
    }

    @Test
    fun `a card that no longer offers a single allow is left for the app`() = runBlocking {
        cached(approval(stepUpRequired = false, actions = listOf("deny")))

        assertEquals(NotificationQuickActions.Outcome.NEEDS_THE_APP, NotificationQuickActions.decide(store, action) { error("nothing to send") })
        assertEquals(emptyList<String>(), queued())
    }

    @Test
    fun `a card that is gone has nothing left to answer`() = runBlocking {
        assertEquals(NotificationQuickActions.Outcome.CARD_GONE, NotificationQuickActions.decide(store, action) { error("nothing to send") })
        assertEquals(emptyList<String>(), queued())
    }

    @Test
    fun `with the app lock on nothing is offered, nothing is read for it, and the card is left to the app`() = runBlocking {
        var asked = 0
        val counting = ApiTransport { req ->
            asked += 1
            inboxOf(approval(stepUpRequired = false)).send(req)
        }
        cached(approval(stepUpRequired = false))

        assertNull(NotificationQuickActions.forWake(store, connection, counting, "approval:ap-1", appLockOn = true))
        assertEquals(0, asked, "the inbox is not read for a button that will not be offered")
        assertEquals(NotificationQuickActions.Outcome.NEEDS_THE_APP, NotificationQuickActions.decide(store, action, appLockOn = true) { error("nothing to send") })
        assertEquals(emptyList<String>(), queued(), "the app asks for its credential first")
        assertEquals(listOf("approval:ap-1"), cards(), "and the card stays to be answered there")
    }

    /** A vault that answers until it is told not to, as a phone's key store does when it will not open. */
    private class VaultThatStops : KeyStoreVault {
        private val inner = InMemoryKeyStoreVault()
        var refusing = false

        override fun write(namespace: String, key: String, value: ByteArray) = inner.write(namespace, key, value)

        override fun read(namespace: String, key: String): ByteArray? {
            check(!refusing) { "the key store would not open" }
            return inner.read(namespace, key)
        }

        override fun deleteNamespace(namespace: String) = inner.deleteNamespace(namespace)
    }

    @Test
    fun `a cache that will not open has not said the card is gone`() = runBlocking {
        val vault = VaultThatStops()
        val root = Files.createTempDirectory("lumenbox-quick-action").toFile()
        try {
            val store = InstallationStore(vault, File(root, "store"))
            store.addConnection(connection)
            NeedsYouInboxCoordinator(connectionId = "org-q", store = store, transportProvider = { inboxOf(approval(stepUpRequired = false)) }).refreshInbox()
            // The card is there, and the storage then will not open to say so.
            vault.refusing = true

            assertEquals(NotificationQuickActions.Outcome.NOT_DONE, NotificationQuickActions.decide(store, action) { error("nothing to send") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `an installation that is no longer on this phone has nothing left to answer`() = runBlocking {
        cached(approval(stepUpRequired = false))
        store.wipeConnection("org-q")

        assertEquals(NotificationQuickActions.Outcome.CARD_GONE, NotificationQuickActions.decide(store, action) { error("nothing to send") })
    }

    @Test
    fun `a tap that came while the phone was locked answers nothing`() = runBlocking {
        cached(approval(stepUpRequired = false))

        assertEquals(NotificationQuickActions.Outcome.PHONE_LOCKED, NotificationQuickActions.decide(store, action, phoneLocked = true) { error("nothing to send") })
        assertEquals(emptyList<String>(), queued())
        assertEquals(listOf("approval:ap-1"), cards(), "the card waits until the phone is unlocked")
    }

    @Test
    fun `a wake is offered the quick action of the card it names, once the inbox has been read`() = runBlocking {
        // The approval needs no proof: offered.
        assertEquals(action, NotificationQuickActions.forWake(store, connection, inboxOf(approval(stepUpRequired = false)), "approval:ap-1"))
        assertEquals(listOf("approval:ap-1"), cards(), "the inbox was read to find it: a wake arrives before this phone has the card")
        // A card that needs a proof: not offered, wherever the wake's summary says.
        assertNull(NotificationQuickActions.forWake(store, connection, inboxOf(approval(stepUpRequired = true)), "approval:ap-1"))
        // Another card than the one the wake names.
        assertNull(NotificationQuickActions.forWake(store, connection, inboxOf(approval(stepUpRequired = false)), "approval:ap-2"))
    }
}
