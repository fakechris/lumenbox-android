package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.secretItem
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.OutboundActionDraft
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * A decision the server no longer has (`INV-2898`): answered elsewhere, or gone with its turn, and
 * the answer is `404 api-not-found`. It is not left in the offline queue to be sent again — where
 * it would stop every decision queued after it — and its card is not left as something to be
 * decided again. The server's own error still comes back.
 */
class QueuedDecisionGoneTest {
    /**
     * An installation whose inbox is what the test says, whose decisions the server answers as the
     * test says — by the item they are about — and which is offline until it is given a transport.
     */
    private class Host(val saved: MutableList<InboxItem>) {
        val root = Files.createTempDirectory("lumenbox-decision-gone").toFile()
        val store = InstallationStore(InMemoryKeyStoreVault(), File(root, "store"))
        val answers = mutableMapOf<String, Pair<Int, String>>()
        val requests = mutableListOf<TransportRequest>()
        var transport: ApiTransport? = null

        /** Runs once the decision's request is in, before the server's answer to it is handed back. */
        var beforeAnswering: (() -> Unit)? = null

        fun answer(itemId: String, status: Int, body: String) {
            answers[itemId] = status to body
        }

        fun goOnline() {
            transport = ApiTransport { req ->
                requests += req
                if (req.path.startsWith("/api/v1/inbox?")) {
                    TransportResponse(
                        200,
                        mapOf("etag" to "\"etag-1\""),
                        LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(items = saved.toList())).toByteArray(StandardCharsets.UTF_8),
                    )
                } else {
                    // A decision about an item: the item's id is in the path, as the request writes it.
                    val (item, answer) = answers.entries.first { req.path.contains(URLEncoder.encode(it.key, "UTF-8")) }
                    beforeAnswering?.invoke()
                    // Taken as it is on the server: an item decided there is no longer listed.
                    if (answer.first in 200..299) saved.removeAll { it.id == item }
                    TransportResponse(answer.first, emptyMap(), answer.second.toByteArray(StandardCharsets.UTF_8))
                }
            }
        }

        fun queued(): Int = store.openOfflineStore("org-a").pendingOutboundCount()
    }

    private fun coordinator(host: Host): NeedsYouInboxCoordinator {
        host.store.addConnection(
            InstallationConnection(
                id = "org-a",
                connId = "c_a",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Roster Corp",
                serverOriginOrRelayUrl = "https://a.lumenbox.example",
            ),
        )
        return NeedsYouInboxCoordinator(connectionId = "org-a", store = host.store, transportProvider = { host.transport })
    }

    private suspend fun NeedsYouInboxCoordinator.cachedIds(): List<String> = readCachedItems().map { it.id }

    @Test
    fun `worker retries only temporary failures with the same decision identity`() = runTest {
        val host = Host(mutableListOf())
        val inbox = coordinator(host)
        val offline = host.store.openOfflineStore("org-a")
        val decision = OutboundActionDraft("decision-key", "decision", "tool_approval", "/api/v1/approvals/A", "{}", 1)
        offline.enqueueOutboundAction(decision)
        host.goOnline()
        for (status in listOf(408, 425, 429, 503)) {
            host.answer("A", status, "{}")
            assertTrue(inbox.replayPendingDecisions().shouldRetry)
            assertEquals(1, host.queued())
        }
        host.transport = ApiTransport { throw java.io.IOException() }
        assertTrue(inbox.replayPendingDecisions().shouldRetry)
        host.goOnline()
        host.answer("A", 200, "{}")
        assertEquals(NeedsYouInboxCoordinator.DecisionReplay(1, false), inbox.replayPendingDecisions())
        assertEquals(0, host.queued())
        assertEquals(List(5) { decision.idempotencyKey }, host.requests.map { it.idempotencyKey })
        assertEquals(NeedsYouInboxCoordinator.DecisionReplay(0, false), inbox.replayPendingDecisions())
    }

    @Test
    fun `worker ignores old sessions and cards and does not schedule a permanent refusal`() = runTest {
        val host = Host(mutableListOf())
        coordinator(host)
        val inbox = NeedsYouInboxCoordinator("org-a", host.store, { host.transport }, organisationSessionId = "c_a")
        val offline = host.store.openOfflineStore("org-a")
        val item = OutboundActionDraft("current", "a", "tool_approval", "/api/v1/approvals/A", "{}", 1, "c_a")
        offline.enqueueOutboundAction(item.copy(idempotencyKey = "old", clientMessageId = "b", organisationSessionId = "old"))
        offline.enqueueOutboundAction(item.copy(idempotencyKey = "card", clientMessageId = "c", kind = "conversation_card_action"))
        offline.enqueueOutboundAction(item)
        host.goOnline()
        host.answer("A", 403, "{}")
        assertEquals(NeedsYouInboxCoordinator.DecisionReplay(0, false), inbox.replayPendingDecisions())
        assertEquals(listOf("current"), host.requests.map { it.idempotencyKey })
        assertEquals(3, host.queued())
        host.transport = ApiTransport { throw OrganisationAuthException(AuthProblem.MISSING_REFRESH_TOKEN) }
        assertEquals(false, inbox.replayPendingDecisions().shouldRetry)
        host.transport = ApiTransport { throw OrganisationAuthException(AuthProblem.REFRESH_FAILED_HTTP, httpStatus = 503) }
        assertTrue(inbox.replayPendingDecisions().shouldRetry)
    }

    @Test
    fun `a decision the server no longer has is not left queued, and its card leaves`() = runTest {
        val host = Host(mutableListOf(secretItem(id = "secret:A")))
        host.goOnline()
        host.answer("secret:A", 404, """{"code":"api-not-found","error":"That request is no longer here."}""")
        val coordinator = coordinator(host)
        assertEquals(listOf("secret:A"), coordinator.refreshInbox().map { it.id })

        val refused = assertThrows(ApiEnvelopeException::class.java) {
            kotlinx.coroutines.runBlocking { coordinator.dismissItem(coordinator.readCachedItems().single()) }
        }
        assertEquals("api-not-found", refused.envelope.code, "the server's own error still comes back")
        assertEquals(emptyList<String>(), coordinator.cachedIds(), "the card is not left as something to be decided again")
        assertEquals(0, host.queued(), "and the action is not left to be sent again")
    }

    @Test
    fun `the server's refusal is what comes back when this phone's storage could not drop the decision`() = runTest {
        val host = Host(mutableListOf(secretItem(id = "secret:A")))
        host.goOnline()
        host.answer("secret:A", 404, """{"code":"api-not-found","error":"That request is no longer here."}""")
        val coordinator = coordinator(host)
        assertEquals(listOf("secret:A"), coordinator.refreshInbox().map { it.id })
        // The server answers, and this phone's storage then takes no more: the directory that holds
        // the queue and the cache is made read-only while the answer is on its way — the decision
        // was queued by then, and what is left to do is to drop it and take its card out.
        val directory = host.root.resolve("store/org-a")
        var refused = false
        host.beforeAnswering = {
            directory.setWritable(false)
            refused = !directory.canWrite()
        }
        try {
            val gone = assertThrows(ApiEnvelopeException::class.java) {
                kotlinx.coroutines.runBlocking { coordinator.dismissItem(coordinator.readCachedItems().single()) }
            }
            assumeTrue(refused, "this test needs a user the file system can refuse")
            // What the server said, not a failure of this phone's storage; that one rides along on it.
            assertEquals("api-not-found", gone.envelope.code)
            assertEquals(1, gone.suppressed.size, "the storage's own failure is kept with the refusal")
        } finally {
            host.beforeAnswering = null
            assertTrue(directory.setWritable(true), "the directory can be written again")
        }

        // The storage back: the decision is dropped by the next flush, as any the server no longer has.
        assertEquals(1, host.queued(), "what could not be dropped waits for the storage to come back")
        coordinator.flushPendingDecisions()
        assertEquals(0, host.queued(), "and is not left to stop the ones queued after it")
    }

    @Test
    fun `a decision the server no longer has does not stop the ones queued after it`() = runTest {
        val host = Host(mutableListOf(secretItem(id = "secret:A"), secretItem(id = "secret:B")))
        host.goOnline()
        val coordinator = coordinator(host)
        assertEquals(listOf("secret:A", "secret:B"), coordinator.refreshInbox().map { it.id })

        // Offline: both decisions wait in the queue.
        host.transport = null
        coordinator.readCachedItems().forEach { coordinator.dismissItem(it) }
        assertEquals(2, host.queued())

        // Back online: the first was answered elsewhere while this phone was away.
        host.answer("secret:A", 404, """{"code":"api-not-found","error":"That request is no longer here."}""")
        host.answer("secret:B", 200, "{}")
        host.goOnline()
        assertEquals(1, coordinator.flushPendingDecisions(), "the second decision is sent")
        assertEquals(0, host.queued(), "and nothing is left in the queue")
    }

    @Test
    fun `after an enterprise session reconnects, a queued decision the server no longer has does not hold back the ones queued after it`() = runTest {
        val host = Host(mutableListOf(secretItem(id = "secret:A"), secretItem(id = "secret:B")))
        host.store.addConnection(
            InstallationConnection(
                id = "org-a",
                connId = "c_a",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Roster Corp",
                serverOriginOrRelayUrl = "https://a.lumenbox.example",
            ),
        )
        // Signed in with the session its decisions are recorded for, as the app replays them after a reconnect (`INV-2939`).
        val coordinator = NeedsYouInboxCoordinator(connectionId = "org-a", store = host.store, transportProvider = { host.transport }, organisationSessionId = "c_a")
        host.goOnline()
        assertEquals(listOf("secret:A", "secret:B"), coordinator.refreshInbox().map { it.id })

        // Offline: both decisions wait in the queue. Back online: the first was answered elsewhere
        // while this phone was away.
        host.transport = null
        coordinator.readCachedItems().forEach { coordinator.dismissItem(it) }
        val outbox = host.store.openOfflineStore("org-a")
        val goneFirst = outbox.pendingOutboundActions().first { it.path.contains(URLEncoder.encode("secret:A", "UTF-8")) }
        assertEquals(2, outbox.pendingOutboundCount())
        host.answer("secret:A", 404, """{"code":"api-not-found","error":"That request is no longer here."}""")
        host.answer("secret:B", 200, "{}")
        host.goOnline()

        val replayed = requireNotNull(coordinator.replayDecisionsAfterReconnect())
        assertEquals(setOf(goneFirst.clientMessageId), replayed.rejectedDecisionIds, "the one the server no longer has is said to be refused, by the decision's own id")
        assertEquals(setOf("secret:B"), replayed.deliveredItemIds, "and the one queued after it is delivered all the same")
        assertEquals(0, outbox.pendingOutboundCount(), "nothing is left in the queue")
    }

    @Test
    fun `a decision refused for another reason is left as it was`() = runTest {
        val host = Host(mutableListOf(secretItem(id = "secret:A")))
        host.goOnline()
        host.answer("secret:A", 403, """{"code":"api-scope-needed","error":"The token does not carry the scope the operation needs."}""")
        val coordinator = coordinator(host)
        coordinator.refreshInbox()

        assertThrows(ApiEnvelopeException::class.java) {
            kotlinx.coroutines.runBlocking { coordinator.dismissItem(coordinator.readCachedItems().single()) }
        }
        assertEquals(listOf("secret:A"), coordinator.cachedIds(), "refused is not gone: the card stays")
        assertEquals(1, host.queued(), "and the action stays, as it did")
    }

    @Test
    fun `a 404 that does not say the request is gone is left as it was`() = runTest {
        val host = Host(mutableListOf(secretItem(id = "secret:A")))
        host.goOnline()
        host.answer("secret:A", 404, """{"code":"no-route","error":"No route matches that request."}""")
        val coordinator = coordinator(host)
        coordinator.refreshInbox()

        val refused = assertThrows(ApiEnvelopeException::class.java) {
            kotlinx.coroutines.runBlocking { coordinator.dismissItem(coordinator.readCachedItems().single()) }
        }
        assertEquals("no-route", refused.envelope.code)
        assertEquals(listOf("secret:A"), coordinator.cachedIds(), "not the server's word for gone: the card stays")
        assertEquals(1, host.queued(), "and the action stays")
    }

    @Test
    fun `the word for gone on another status is left as it was`() = runTest {
        val host = Host(mutableListOf(secretItem(id = "secret:A")))
        host.goOnline()
        host.answer("secret:A", 410, """{"code":"api-not-found","error":"That request is no longer here."}""")
        val coordinator = coordinator(host)
        coordinator.refreshInbox()

        assertThrows(ApiEnvelopeException::class.java) {
            kotlinx.coroutines.runBlocking { coordinator.dismissItem(coordinator.readCachedItems().single()) }
        }
        assertEquals(listOf("secret:A"), coordinator.cachedIds(), "not the status the contract answers gone with: the card stays")
        assertEquals(1, host.queued(), "and the action stays")
    }

    @Test
    fun `a queued decision refused for another reason still waits, and still holds the queue`() = runTest {
        val host = Host(mutableListOf(secretItem(id = "secret:A"), secretItem(id = "secret:B")))
        host.goOnline()
        val coordinator = coordinator(host)
        coordinator.refreshInbox()
        host.transport = null
        coordinator.readCachedItems().forEach { coordinator.dismissItem(it) }
        assertEquals(2, host.queued())

        host.answer("secret:A", 403, """{"code":"api-scope-needed","error":"The token does not carry the scope the operation needs."}""")
        host.answer("secret:B", 200, "{}")
        host.goOnline()
        assertEquals(0, coordinator.flushPendingDecisions(), "not gone: nothing is dropped, and the order is kept")
        assertEquals(2, host.queued())
    }
}
