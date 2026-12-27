package com.lumenopen.lumenbox.push

import com.lumenopen.lumenbox.approvalItem
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.WakePayload
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.outboxItem
import com.lumenopen.lumenbox.questionItem
import com.lumenopen.lumenbox.secretItem
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * What a notification offers to do where the person sees it (`INV-2276`): only an approval that
 * needs no proof and offers a single allow may be allowed once from its notice. Everything else
 * is answered in the app. The buttons go on a notice once the wake has been enriched — never on
 * the fallback, which is posted before anything is known of the card — and they follow the notice:
 * it goes up as soon as the wake has been read, and nothing about the card can hold it back.
 */
class NotificationQuickActionTest {
    private fun card(item: InboxItem): InboxDecisionItem = InboxDecisionItem.from(item)

    @Test
    fun `an approval that needs no proof and offers a single allow may be allowed once from its notice`() {
        assertEquals(
            NotificationQuickAction(connectionId = "org-a", itemId = "approval:ap-1", canDeny = true),
            NotificationQuickAction.forCard("org-a", card(approvalItem(stepUpRequired = false))),
        )
    }

    @Test
    fun `a card that needs a proof is answered in the app, not from its notice`() {
        assertNull(NotificationQuickAction.forCard("org-a", card(approvalItem(stepUpRequired = true))))
    }

    @Test
    fun `an approval that offers no single allow has no quick action`() {
        assertNull(NotificationQuickAction.forCard("org-a", card(approvalItem(stepUpRequired = false, actions = listOf("deny")))))
        assertNull(NotificationQuickAction.forCard("org-a", card(approvalItem(stepUpRequired = false, scopes = listOf("session")))))
    }

    @Test
    fun `no card, or a card that is not an approval, has no quick action`() {
        assertNull(NotificationQuickAction.forCard("org-a", null))
        assertNull(NotificationQuickAction.forCard("org-a", card(questionItem())))
        assertNull(NotificationQuickAction.forCard("org-a", card(outboxItem(stepUpRequired = false))))
        assertNull(NotificationQuickAction.forCard("org-a", card(secretItem())))
    }

    @Test
    fun `a notice goes up as soon as the wake is read, and its buttons follow once the card is asked`() = runTest {
        val root = Files.createTempDirectory("lumenbox-quick-action").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(root, "store"))
            store.addConnection(
                InstallationConnection(
                    id = "org-q",
                    connId = "c_q",
                    kind = InstallationConnection.Kind.ORGANISATION,
                    displayName = "Quick Corp",
                    serverOriginOrRelayUrl = "https://quick.lumenbox.example",
                ),
            )
            val posted = mutableListOf<DisplayedNotification>()
            val order = mutableListOf<String>()
            val asked = mutableListOf<Pair<String, String>>()
            val action = NotificationQuickAction(connectionId = "org-q", itemId = "approval:ap-1")
            var offered: NotificationQuickAction? = action
            var askingFails = false
            val transport = ApiTransport { req ->
                TransportResponse(
                    statusCode = 200,
                    body = """{"seq": 7, "itemId": "approval:ap-1", "kind": "approval", "title": "Allow git push",
                        "body": "Nova wants to push to origin", "at": "2026-11-27T22:40:00Z"}""".toByteArray(StandardCharsets.UTF_8),
                )
            }
            val coordinator = WakeNotificationCoordinator(
                store = store,
                transportForConnection = { transport },
                postOrUpdateNotification = {
                    order += "posted"
                    posted += it
                },
                quickActionFor = { connection, handed, itemId ->
                    // The transport that read the wake is the one to read the card with: nothing is opened twice.
                    assertSame(transport, handed)
                    order += "asked"
                    asked += connection.id to itemId
                    if (askingFails) error("the inbox would not open")
                    offered
                },
            )
            val wake = WakePayload(connId = "c_q", seq = 7)

            val notice = coordinator.handleWakeMessage(wake)
            assertEquals(listOf("posted", "posted", "asked", "posted"), order, "the fallback, the notice, and only then the asking")
            assertNull(posted[0].quickAction, "the fallback is posted before anything is known of the card")
            assertNull(posted[1].quickAction, "the notice does not wait for the buttons")
            assertSame(posted[2], notice, "what a wake ends with is the notice last put up")
            assertEquals(action, notice.quickAction)
            assertEquals(posted[1].copy(quickAction = action), notice, "the buttons change nothing else on the notice")
            assertEquals(listOf("org-q" to "approval:ap-1"), asked, "asked for the connection and the item the wake names")

            offered = null
            order.clear()
            val plain = requireNotNull(coordinator.enrich(wake))
            assertNull(plain.quickAction, "a card with nothing to offer leaves the notice as it went up")
            assertEquals(listOf("posted", "asked"), order)

            askingFails = true
            order.clear()
            // The card is what could not be read: the notice stands, as it went up, and opens the app.
            val stillSaid = requireNotNull(coordinator.enrich(wake)) { "a failing asking does not take the notice down" }
            assertEquals("Allow git push", stillSaid.title)
            assertNull(stillSaid.quickAction)
            assertEquals(listOf("posted", "asked"), order)
            assertEquals(3, asked.size)
        } finally {
            root.deleteRecursively()
        }
    }
}
