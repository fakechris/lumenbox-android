package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.secretItem
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * What goes into the inbox cache is ordered against what is taken out of it (`INV-2584`). A card
 * the server says is gone is taken out; a listing that was asked for before that and answered
 * after it holds the card still, and would put it back. So a listing drops what was taken out
 * while it was out — and nothing else: what is taken out before it set out is the server's to
 * ask again. Every place a listing of the inbox goes into the cache goes through this.
 */
class InboxCacheOrderTest {
    private val root = Files.createTempDirectory("lumenbox-inbox-order").toFile()
    private val vault = InMemoryKeyStoreVault()
    private val store = InstallationStore(vault, File(root, "store"))
    private val connection = "org-order"
    private val offline by lazy { store.openOfflineStore(connection) }

    init {
        store.addConnection(
            InstallationConnection(
                id = connection,
                connId = "c_order",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Order Corp",
                serverOriginOrRelayUrl = "https://order.lumenbox.example",
            ),
        )
    }

    /** The server's side of a read: it says when it is asked, and answers once it may. */
    private class Held<out T>(private val answer: T) {
        val asked = CompletableDeferred<Unit>()
        val mayAnswer = CompletableDeferred<Unit>()

        suspend fun awaitTurn(): T {
            asked.complete(Unit)
            mayAnswer.await()
            return answer
        }

        /** The same answer, to a read that is not held. */
        suspend fun answered(): T = answer
    }

    private fun heldListing(vararg ids: String) = Held(ids.map { secretItem(id = it, name = it) }.toList())

    private fun ids(items: List<InboxItem>): List<String> = items.map { it.id }

    @Test
    fun `a read that was out while a card was taken out does not put it back`() = runTest {
        InboxCache.write(offline, listOf(secretItem()))
        // The listing was made while the card was still in it, with a new card beside it.
        val held = heldListing("secret:GITHUB_TOKEN", "secret:OTHER")
        val out = async { InboxCache.reading(offline) { held.awaitTurn() } }
        held.asked.await()
        assertEquals(emptyList<InboxItem>(), InboxCache.remove(offline, "secret:GITHUB_TOKEN"), "taken out as the card is found gone")

        held.mayAnswer.complete(Unit)
        // The rest of the listing is kept: only the card that left is dropped.
        assertEquals(listOf("secret:OTHER"), ids(checkNotNull(out.await())), "what the read publishes")
        assertEquals(listOf("secret:OTHER"), ids(InboxCache.read(offline)), "what the cache holds")
    }

    @Test
    fun `a read that set out after a card was taken out keeps what the server sends`() = runTest {
        InboxCache.write(offline, listOf(secretItem()))
        InboxCache.remove(offline, "secret:GITHUB_TOKEN")
        // The server asks again under the card that left, and has another one.
        val answered = InboxCache.reading(offline) { heldListing("secret:GITHUB_TOKEN", "secret:OTHER").answered() }

        assertEquals(listOf("secret:GITHUB_TOKEN", "secret:OTHER"), ids(checkNotNull(answered)), "what was taken out is not kept out of a later asking")
        assertEquals(listOf("secret:GITHUB_TOKEN", "secret:OTHER"), ids(InboxCache.read(offline)))
    }

    @Test
    fun `of two reads out at once each drops what was taken out after it set out`() = runTest {
        InboxCache.write(offline, listOf(secretItem(), secretItem(id = "secret:OTHER", name = "OTHER")))
        val first = heldListing("secret:GITHUB_TOKEN", "secret:OTHER", "secret:THIRD")
        // Asked after the first card left — and the server asks again under that card.
        val second = heldListing("secret:GITHUB_TOKEN", "secret:OTHER", "secret:THIRD")
        val one = async { InboxCache.reading(offline) { first.awaitTurn() } }
        first.asked.await()
        InboxCache.remove(offline, "secret:GITHUB_TOKEN")
        val two = async { InboxCache.reading(offline) { second.awaitTurn() } }
        second.asked.await()
        InboxCache.remove(offline, "secret:OTHER")

        first.mayAnswer.complete(Unit)
        assertEquals(listOf("secret:THIRD"), ids(checkNotNull(one.await())), "the first was out for both")
        second.mayAnswer.complete(Unit)
        assertEquals(
            listOf("secret:GITHUB_TOKEN", "secret:THIRD"),
            ids(checkNotNull(two.await())),
            "the second was out for the second only: the first card had left before it set out",
        )
        assertEquals(
            listOf("secret:GITHUB_TOKEN", "secret:THIRD"),
            ids(InboxCache.read(offline)),
            "the cache holds what the read that came in last kept",
        )
    }

    @Test
    fun `a read that came back with nothing puts nothing in, and one that failed is back with nothing`() = runTest {
        InboxCache.write(offline, listOf(secretItem()))
        assertNull(InboxCache.reading(offline) { null })
        assertEquals(listOf("secret:GITHUB_TOKEN"), ids(InboxCache.read(offline)), "nothing went in")

        val failed = assertThrows(IllegalStateException::class.java) {
            runBlocking { InboxCache.reading(offline) { error("the server did not answer") } }
        }
        assertEquals("the server did not answer", failed.message, "the failure comes back as it was")
        assertThrows(CancellationException::class.java) {
            runBlocking { InboxCache.reading(offline) { throw CancellationException("the read was cancelled") } }
        }
        assertEquals(listOf("secret:GITHUB_TOKEN"), ids(InboxCache.read(offline)), "still nothing went in")
    }

    @Test
    fun `what a read keeps is what its caller is asked to put in, where the caller still may`() = runTest {
        val held = heldListing("secret:GITHUB_TOKEN")
        val cached = mutableListOf<List<InboxItem>>()
        val dropped = mutableListOf<Int>()
        val out = async { InboxCache.reading(connection, cache = { kept, gone -> cached += kept; dropped += gone }) { held.awaitTurn() } }
        held.asked.await()
        InboxCache.remove(offline, "secret:GITHUB_TOKEN")
        held.mayAnswer.complete(Unit)
        assertEquals(emptyList<InboxItem>(), out.await())
        assertEquals(listOf(emptyList<InboxItem>()), cached, "the caller is asked to put in what was kept")
        assertEquals(listOf(1), dropped, "and told how many cards were dropped from what the server sent")

        // A caller that may not put anything in any more — its session is over — refuses, and its
        // refusal comes back.
        val refused = assertThrows(CancellationException::class.java) {
            runBlocking {
                InboxCache.reading(connection, cache = { _, _ -> throw CancellationException("the session is over") }) { heldListing("secret:OTHER").answered() }
            }
        }
        assertEquals("the session is over", refused.message)
    }

    @Test
    fun `the organisation session's own read of the inbox does not put the card back either`() = runTest {
        val sessionConnection = "org-session"
        store.addConnection(
            InstallationConnection(
                id = sessionConnection,
                connId = "c_session",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Session Corp",
                serverOriginOrRelayUrl = "https://session.lumenbox.example",
            ),
        )
        val sessionOffline = store.openOfflineStore(sessionConnection)
        InboxCache.write(sessionOffline, listOf(secretItem()))
        val body = LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(items = listOf(secretItem()))).toByteArray(StandardCharsets.UTF_8)
        val held = Held(TransportResponse(200, emptyMap(), body))
        val tokens = OrganisationTokenManager(
            store,
            vault,
            File(root, "locks"),
            refreshRoundTrip = { _, _ -> error("the session does not expire in this test") },
        )
        val sessions = OrganisationSessionCoordinator(
            store,
            vault,
            PkceOAuthClient(unauthenticatedRoundTrip = { _, _ -> error("nothing is asked without a session") }),
            tokens,
            authenticatedRoundTrip = { _, request, _ ->
                assertEquals("/api/v1/inbox", request.path)
                held.awaitTurn()
            },
        )
        tokens.seedAuthenticatedSession(sessionConnection, "access-session", refreshToken = "refresh-session")

        val out = async { sessions.refreshInbox(sessionConnection) }
        held.asked.await()
        assertEquals(emptyList<InboxItem>(), InboxCache.remove(sessionOffline, "secret:GITHUB_TOKEN"), "taken out while the session's read was out")

        held.mayAnswer.complete(Unit)
        assertEquals(emptyList<String>(), out.await().map { it.id }, "what the session publishes")
        assertEquals(emptyList<InboxItem>(), InboxCache.read(sessionOffline), "what the cache holds")
    }
}
