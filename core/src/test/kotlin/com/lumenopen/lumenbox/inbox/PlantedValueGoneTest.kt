package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.secretItem
import com.lumenopen.lumenbox.security.JcaP256StepUpSigner
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * A planted value the server no longer asks for (`INV-2584`): the answer comes back `api-not-found`,
 * and the card must not stay on this phone as something that can still be submitted — while all that
 * makes it a secret here still holds: nothing of it is kept, what was typed is wiped, and the server's
 * own error still comes back to be shown. Every other refusal leaves the card where it is. And the
 * card stays out: a listing of the inbox that was asked for before it left, and answered after,
 * holds it still — it is not published over the card's leaving.
 */
class PlantedValueGoneTest {
    private class Host(val saved: MutableList<com.lumenopen.lumenbox.generated.models.InboxItem>) {
        val root = Files.createTempDirectory("lumenbox-planted-gone").toFile()
        val store = InstallationStore(InMemoryKeyStoreVault(), File(root, "store"))
        var answerStatus = 404
        var answerBody = """{"code":"api-not-found","error":"That request is no longer here."}"""
        val requests = mutableListOf<TransportRequest>()
        val transport = ApiTransport { req ->
            requests += req
            when {
                req.path.startsWith("/api/v1/inbox?") -> {
                    val body = LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(items = saved.toList()))
                    TransportResponse(200, mapOf("etag" to "\"etag-1\""), body.toByteArray(StandardCharsets.UTF_8))
                }
                req.path.endsWith("/answer") -> TransportResponse(answerStatus, emptyMap(), answerBody.toByteArray(StandardCharsets.UTF_8))
                else -> TransportResponse(404, emptyMap(), """{"code":"api-not-found","error":"no such thing"}""".toByteArray(StandardCharsets.UTF_8))
            }
        }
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
        // Saving a secret always carries a proof over the value itself, so the request needs a
        // real signer to get as far as the server's answer.
        val (signer, _) = JcaP256StepUpSigner.generate("key_test_secret_gone")
        return NeedsYouInboxCoordinator(
            connectionId = "org-a",
            store = host.store,
            transportProvider = { host.transport },
            stepUpAuthenticator = { challenge, _ -> signer.sign(challenge) },
            deviceIdProvider = { "dev_phone" },
        )
    }

    private suspend fun NeedsYouInboxCoordinator.secretCard(): InboxDecisionItem.SecretPrompt =
        readCachedItems().single() as InboxDecisionItem.SecretPrompt

    /** The number the shell shows over this installation; it follows what the cache holds. */
    private fun Host.needsYouCount(): Int = store.listConnections().single { it.id == "org-a" }.needsYouCount

    @Test
    fun `a secret the server no longer has does not stay as something to submit`() = runTest {
        val host = Host(mutableListOf(secretItem()))
        val coordinator = coordinator(host)
        assertEquals(listOf("secret:GITHUB_TOKEN"), coordinator.refreshInbox().map { it.id })

        val typed = "ghp_synthetic_not_a_real_token".toCharArray()
        val gone = assertThrows(ApiEnvelopeException::class.java) {
            kotlinx.coroutines.runBlocking { coordinator.submitSecretDirectToVault(coordinator.secretCard(), typed) }
        }
        // The server's own word still comes back, to be shown as it is.
        assertEquals("api-not-found", gone.envelope.code)
        assertTrue(typed.all { it == '\u0000' }, "what was typed is wiped, failed or not")
        assertEquals(
            emptyList<String>(),
            coordinator.readCachedItems().map { it.id },
            "the card is gone: it is not left here as something that can still be submitted",
        )
        assertEquals(0, host.store.openOfflineStore("org-a").pendingOutboundCount(), "a secret is never queued, and this failure is not retried")
        // The count the shell shows follows the cache.
        assertEquals(0, host.needsYouCount())
    }

    @Test
    fun `a secret refused for another reason is left to be answered again`() = runTest {
        val host = Host(mutableListOf(secretItem()))
        val coordinator = coordinator(host)
        coordinator.refreshInbox()
        // The proof over the value is refused (`403 step-up-invalid`): refused, not gone.
        host.answerStatus = 403
        host.answerBody = """{"code":"step-up-invalid","error":"The step-up proof does not hold."}"""

        val typed = "ghp_synthetic_not_a_real_token".toCharArray()
        val refused = assertThrows(ApiEnvelopeException::class.java) {
            kotlinx.coroutines.runBlocking { coordinator.submitSecretDirectToVault(coordinator.secretCard(), typed) }
        }
        assertEquals("step-up-invalid", refused.envelope.code)
        assertTrue(typed.all { it == '\u0000' })
        assertEquals(
            listOf("secret:GITHUB_TOKEN"),
            coordinator.readCachedItems().map { it.id },
            "refused is not gone: the card stays, and can be answered again",
        )
        assertEquals(1, host.needsYouCount(), "and the shell still counts it")
    }

    @Test
    fun `a 404 that does not say the request is gone keeps the card`() = runTest {
        val host = Host(mutableListOf(secretItem()))
        val coordinator = coordinator(host)
        coordinator.refreshInbox()
        // `api-not-found` is the only thing the contract answers 404 with here. A 404 saying
        // something else is not the server's word for gone — it may be something in front of it,
        // speaking of a route — and the request may well still be there.
        host.answerBody = """{"code":"no-route","error":"No route matches that request."}"""

        val typed = "ghp_synthetic_not_a_real_token".toCharArray()
        val refused = assertThrows(ApiEnvelopeException::class.java) {
            kotlinx.coroutines.runBlocking { coordinator.submitSecretDirectToVault(coordinator.secretCard(), typed) }
        }
        assertEquals("no-route", refused.envelope.code)
        assertTrue(typed.all { it == '\u0000' }, "what was typed is wiped, failed or not")
        assertEquals(
            listOf("secret:GITHUB_TOKEN"),
            coordinator.readCachedItems().map { it.id },
            "a 404 is not gone by itself: the card stays, and can be answered again",
        )
        assertEquals(1, host.needsYouCount(), "and the shell still counts it")
        assertEquals(0, host.store.openOfflineStore("org-a").pendingOutboundCount(), "a secret is never queued")
    }

    @Test
    fun `a 404 with no error to read keeps the card`() = runTest {
        val host = Host(mutableListOf(secretItem()))
        val coordinator = coordinator(host)
        coordinator.refreshInbox()
        // What a reverse proxy says for a path it does not know: no error of the server's in it.
        host.answerBody = "<html><body>404 page not found</body></html>"

        val typed = "ghp_synthetic_not_a_real_token".toCharArray()
        val refused = assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking { coordinator.submitSecretDirectToVault(coordinator.secretCard(), typed) }
        }
        assertEquals("Inbox operation failed with HTTP 404", refused.message)
        assertTrue(typed.all { it == '\u0000' }, "what was typed is wiped, failed or not")
        assertEquals(
            listOf("secret:GITHUB_TOKEN"),
            coordinator.readCachedItems().map { it.id },
            "the failure still comes back, and the card stays",
        )
    }

    @Test
    fun `the word for gone on another status keeps the card`() = runTest {
        val host = Host(mutableListOf(secretItem()))
        val coordinator = coordinator(host)
        coordinator.refreshInbox()
        // The contract answers 404 with this code and nothing else; a card is taken away on that
        // and only on that.
        host.answerStatus = 410

        val typed = "ghp_synthetic_not_a_real_token".toCharArray()
        val refused = assertThrows(ApiEnvelopeException::class.java) {
            kotlinx.coroutines.runBlocking { coordinator.submitSecretDirectToVault(coordinator.secretCard(), typed) }
        }
        assertEquals("api-not-found", refused.envelope.code)
        assertTrue(typed.all { it == '\u0000' }, "what was typed is wiped, failed or not")
        assertEquals(
            listOf("secret:GITHUB_TOKEN"),
            coordinator.readCachedItems().map { it.id },
            "not the status the contract answers gone with: the card stays",
        )
    }

    /** A transport that holds the inbox listing back until [listingMayComeBack], and says when it was asked. */
    private class SlowListing(private val inner: ApiTransport) {
        val listingAsked = CompletableDeferred<Unit>()
        val listingMayComeBack = CompletableDeferred<Unit>()
        val transport = ApiTransport { req ->
            if (req.path.startsWith("/api/v1/inbox?")) {
                listingAsked.complete(Unit)
                listingMayComeBack.await()
            }
            inner.send(req)
        }
    }

    private suspend fun NeedsYouInboxCoordinator.answerGone(characters: String = "ghp_synthetic_not_a_real_token"): ApiEnvelopeException {
        val gone = assertThrows(ApiEnvelopeException::class.java) {
            kotlinx.coroutines.runBlocking { submitSecretDirectToVault(secretCard(), characters.toCharArray()) }
        }
        assertEquals("api-not-found", gone.envelope.code)
        return gone
    }

    @Test
    fun `a listing asked for before the card was taken out does not put it back`() = runTest {
        val host = Host(mutableListOf(secretItem()))
        val coordinator = coordinator(host)
        coordinator.refreshInbox()
        // The inbox is asked for again, and is slow to answer: what it answers was made while the
        // card was still in it — with a new card beside it — and arrives after the card's own
        // answer said it was gone.
        val slow = SlowListing(host.transport)
        val out = async { coordinator.refreshInbox(transport = slow.transport) }
        slow.listingAsked.await()
        coordinator.answerGone()
        assertEquals(emptyList<String>(), coordinator.readCachedItems().map { it.id }, "taken out as it is answered")
        host.saved += secretItem(id = "secret:OTHER", name = "OTHER")

        slow.listingMayComeBack.complete(Unit)
        // The listing holds both; what it publishes is the card that is still the server's to ask.
        assertEquals(listOf("secret:OTHER"), out.await().map { it.id }, "what the slow listing publishes")
        assertEquals(listOf("secret:OTHER"), coordinator.readCachedItems().map { it.id }, "what the cache holds once it is published")
        assertEquals(1, host.needsYouCount())
    }

    @Test
    fun `the directory's own read of the inbox does not put the card back either`() = runTest {
        val host = Host(mutableListOf(secretItem()))
        val coordinator = coordinator(host)
        coordinator.refreshInbox()
        // The directory reads the first page of the inbox when something in it changed.
        val slow = SlowListing(host.transport)
        val directory = ConversationAndBoardCoordinator(connectionId = "org-a", store = host.store, transportProvider = { slow.transport })
        val out = async { directory.refreshInboxSnapshot() }
        slow.listingAsked.await()
        coordinator.answerGone()

        slow.listingMayComeBack.complete(Unit)
        assertEquals(emptyList<String>(), out.await().map { it.id }, "what the directory publishes")
        assertEquals(emptyList<String>(), coordinator.readCachedItems().map { it.id }, "what the cache holds once it is published")
        assertEquals(0, host.needsYouCount())
    }

    @Test
    fun `a listing asked for after the card was taken out publishes what the server sends`() = runTest {
        val host = Host(mutableListOf(secretItem()))
        val coordinator = coordinator(host)
        coordinator.refreshInbox()
        coordinator.answerGone()
        // The server no longer lists that card, and has another one since.
        host.saved[0] = secretItem(id = "secret:OTHER", name = "OTHER")

        assertEquals(listOf("secret:OTHER"), coordinator.refreshInbox().map { it.id })
        assertEquals(listOf("secret:OTHER"), coordinator.readCachedItems().map { it.id }, "what was taken out is not kept out of what is asked for after it")
        assertEquals(1, host.needsYouCount())
    }

    @Test
    fun `the server's refusal is what comes back when the card cannot be taken out of the cache`() = runTest {
        val host = Host(mutableListOf(secretItem()))
        val coordinator = coordinator(host)
        coordinator.refreshInbox()
        // The cache is there and then cannot be written: the directory that holds it is made read-only.
        val cacheFile = host.root.walkTopDown().first { it.name == "inboxSnapshot.bin" }
        assertTrue(cacheFile.parentFile.setWritable(false), "the cache's directory is made read-only")
        assumeTrue(!cacheFile.parentFile.canWrite(), "this test needs a user the file system can refuse")
        try {
            val typed = "ghp_synthetic_not_a_real_token".toCharArray()
            val gone = assertThrows(ApiEnvelopeException::class.java) {
                kotlinx.coroutines.runBlocking { coordinator.submitSecretDirectToVault(coordinator.secretCard(), typed) }
            }
            // What the server said, not a failure of this phone's storage; that one rides along on it.
            assertEquals("api-not-found", gone.envelope.code)
            assertEquals(1, gone.suppressed.size, "the cache's own failure is kept with the refusal")
            assertTrue(typed.all { it == '\u0000' }, "what was typed is wiped, failed or not")
        } finally {
            cacheFile.parentFile.setWritable(true)
        }
    }

    @Test
    fun `a listing that dropped a card does not keep the tag of what the server sent`() = runTest {
        val host = Host(mutableListOf(secretItem()))
        val coordinator = coordinator(host)
        // The server's listing, and the tag it goes by: a read that sends the tag back is answered `304`.
        var tag = "\"e1\""
        var listed = listOf("secret:GITHUB_TOKEN")
        val listingAsked = CompletableDeferred<Unit>()
        val listingMayComeBack = CompletableDeferred<Unit>()
        var holdNext = false
        val sentTags = mutableListOf<String?>()
        val transport = ApiTransport { req ->
            if (!req.path.startsWith("/api/v1/inbox?")) return@ApiTransport host.transport.send(req)
            if (holdNext) {
                holdNext = false
                listingAsked.complete(Unit)
                listingMayComeBack.await()
            }
            sentTags += req.headers["If-None-Match"]
            val body = LumenBoxJson.default.encodeToString(
                InboxPage.serializer(),
                InboxPage(items = listed.map { secretItem(id = it, name = it) }),
            ).toByteArray(StandardCharsets.UTF_8)
            if (req.headers["If-None-Match"] == tag) TransportResponse(304, mapOf("etag" to tag)) else TransportResponse(200, mapOf("etag" to tag), body)
        }
        assertEquals(listOf("secret:GITHUB_TOKEN"), coordinator.refreshInbox(transport = transport).map { it.id })

        // A read is out when the card is found gone — and the server, by the time it answers, has
        // another card and asks for the first one again.
        holdNext = true
        val out = async { coordinator.refreshInbox(transport = transport) }
        listingAsked.await()
        coordinator.answerGone()
        tag = "\"e2\""
        listed = listOf("secret:GITHUB_TOKEN", "secret:OTHER")
        listingMayComeBack.complete(Unit)
        assertEquals(listOf("secret:OTHER"), out.await().map { it.id }, "the card taken out while the read was out is not put back by it")

        // The next read is the server's to answer: what is cached is not the list its tag names.
        assertEquals(
            listOf("secret:GITHUB_TOKEN", "secret:OTHER"),
            coordinator.refreshInbox(transport = transport).map { it.id },
            "a tag of a list a card was dropped from is not kept to be answered 304 against",
        )
        assertEquals(listOf(null, "\"e1\"", null), sentTags)
        // A read that dropped nothing keeps the tag, and the server may answer `304` to it.
        assertEquals(listOf("secret:GITHUB_TOKEN", "secret:OTHER"), coordinator.refreshInbox(transport = transport).map { it.id })
        assertEquals(listOf(null, "\"e1\"", null, "\"e2\""), sentTags)
    }

    @Test
    fun `a cache that cannot be opened says nothing, where an empty one says nothing is in it`() = runTest {
        val host = Host(mutableListOf())
        coordinator(host)
        host.store.addConnection(
            InstallationConnection(
                id = "org-empty",
                connId = "c_empty",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Quiet Corp",
                serverOriginOrRelayUrl = "https://empty.lumenbox.example",
            ),
        )
        val empty = NeedsYouInboxCoordinator(connectionId = "org-empty", store = host.store, transportProvider = { null })
        val unopened = NeedsYouInboxCoordinator(connectionId = "org-never-paired", store = host.store, transportProvider = { null })

        // Over every installation, both read as nothing.
        assertEquals(emptyList<InboxDecisionItem>(), empty.readCachedItems())
        assertEquals(emptyList<InboxDecisionItem>(), unopened.readCachedItems())
        // For a screen deciding what to show, an empty box is an answer; an unopened one is not.
        assertEquals(emptyList<InboxDecisionItem>(), empty.readCachedItemsOrNull())
        assertNull(unopened.readCachedItemsOrNull())
    }
}
