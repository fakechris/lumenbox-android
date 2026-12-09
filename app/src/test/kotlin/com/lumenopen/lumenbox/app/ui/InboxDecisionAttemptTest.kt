package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.generated.models.InboxSecret
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.security.JcaP256StepUpSigner
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * What a screen shows once an attempt to answer something is over (`INV-2584`): made or failed, the
 * cache as the attempt left it. The coordinator is the real one, over a transport that answers as
 * the contract says; the secret is synthetic and never leaves this process.
 */
class InboxDecisionAttemptTest {
    private class Host(val answerStatus: Int, val answerBody: String) {
        val store = InstallationStore(InMemoryKeyStoreVault(), File(Files.createTempDirectory("lumenbox-inbox-attempt").toFile(), "store"))

        fun coordinator(): NeedsYouInboxCoordinator {
            store.addConnection(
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
            val (signer, _) = JcaP256StepUpSigner.generate("key_test_inbox_attempt")
            return NeedsYouInboxCoordinator(
                connectionId = "org-a",
                store = store,
                transportProvider = {
                    ApiTransport { request ->
                        when {
                            request.path.startsWith("/api/v1/inbox?") -> TransportResponse(
                                200,
                                mapOf("etag" to "\"etag-1\""),
                                LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(items = listOf(CARD)))
                                    .toByteArray(StandardCharsets.UTF_8),
                            )
                            else -> TransportResponse(answerStatus, emptyMap(), answerBody.toByteArray(StandardCharsets.UTF_8))
                        }
                    }
                },
                stepUpAuthenticator = { challenge, _ -> signer.sign(challenge) },
                deviceIdProvider = { "dev_phone" },
            )
        }
    }

    /** One attempt to save the card's secret, as a screen makes it: the list it shows is written down as the attempt settles. */
    private suspend fun attemptSave(host: Host, shown: MutableList<List<InboxDecisionItem>>): Throwable? {
        val coordinator = host.coordinator()
        val prompt = coordinator.refreshInbox().single() as InboxDecisionItem.SecretPrompt
        return runCatching {
            runInboxDecision(readCached = { coordinator.readCachedItemsOrNull() }, onSettled = { shown += it }) {
                coordinator.submitSecretDirectToVault(prompt, "ghp_synthetic_not_a_real_token".toCharArray())
            }
        }.exceptionOrNull()
    }

    @Test
    fun `a card the server no longer has leaves the screen's list, though the attempt failed`() = runBlocking {
        val host = Host(404, """{"code":"api-not-found","error":"That request is no longer here."}""")
        val shown = mutableListOf<List<InboxDecisionItem>>()

        val failure = attemptSave(host, shown)

        assertTrue(failure is ApiEnvelopeException && failure.envelope.code == "api-not-found", "the failure still comes back, to be worded")
        assertEquals(listOf(emptyList<InboxDecisionItem>()), shown.map { it.toList() }, "the screen is given the cache as the attempt left it")
    }

    @Test
    fun `a failure that leaves the card gives the screen the list with it`() = runBlocking {
        val host = Host(403, """{"code":"step-up-invalid","error":"The step-up proof does not hold."}""")
        val shown = mutableListOf<List<InboxDecisionItem>>()

        val failure = attemptSave(host, shown)

        assertTrue(failure is ApiEnvelopeException, "refused, not gone")
        assertEquals(listOf(listOf(CARD.id)), shown.map { list -> list.map { it.id } }, "the list is read again all the same")
    }

    @Test
    fun `the coroutine's own cancellation gives the screen the list all the same`() {
        val shown = mutableListOf<List<InboxDecisionItem>>()

        assertThrows(CancellationException::class.java) {
            runBlocking<Unit> {
                runInboxDecision(readCached = { emptyList() }, onSettled = { shown += it }) {
                    throw CancellationException("the screen was left")
                }
            }
        }

        assertEquals(listOf(emptyList<InboxDecisionItem>()), shown)
    }

    @Test
    fun `a cache that cannot be read leaves the screen as it is, and the failure as it was`() = runBlocking {
        val failure = IllegalStateException("the server said no")
        val shown = mutableListOf<List<InboxDecisionItem>>()

        val cameBack = runCatching {
            runInboxDecision(readCached = { throw IllegalStateException("cache unreadable") }, onSettled = { shown += it }) { throw failure }
        }.exceptionOrNull()

        assertEquals(failure, cameBack, "an unreadable cache does not take the failure's place")
        assertEquals(emptyList<List<InboxDecisionItem>>(), shown)
    }

    @Test
    fun `a secret is asked for only while its card is in the list`() {
        val list = listOf(InboxDecisionItem.from(CARD), InboxDecisionItem.from(CARD.copy(id = "secret:OTHER")))

        assertTrue(stillAsked("secret:OTHER", list))
        assertFalse(stillAsked("secret:GONE", list), "a prompt whose card left the list closes")
    }

    @Test
    fun `a failure's sentence outlives the dock only when the dock's card is gone`() {
        val sentence = "Not submitted (api-not-found): That request is no longer here."
        val stillThere = listOf(InboxDecisionItem.from(CARD))

        assertEquals(sentence, sentenceForAGoneCard(CARD.id, emptyList(), sentence), "the dock is about to leave: the page says it")
        assertNull(sentenceForAGoneCard(CARD.id, stillThere, sentence), "the dock is still there to say it itself")
        assertNull(sentenceForAGoneCard(CARD.id, emptyList(), null), "nothing failed: the card left because it was answered")
    }

    @Test
    fun `a cache that will not open gives the screen nothing, where an empty one gives it an empty list`() = runBlocking {
        var told: List<InboxDecisionItem>? = null
        var emptied: List<InboxDecisionItem>? = null

        runCatching {
            runInboxDecision(readCached = { null }, onSettled = { told = it }) { throw IllegalStateException("the server said no") }
        }
        runCatching {
            runInboxDecision(readCached = { emptyList() }, onSettled = { emptied = it }) { throw IllegalStateException("the server said no") }
        }

        assertNull(told, "a cache that could not be opened says nothing: no card comes off the screen")
        assertEquals(emptyList<InboxDecisionItem>(), emptied, "an empty cache is an answer")
    }

    @Test
    fun `nothing is said about a card when the cache could not be read`() {
        val sentence = "Not submitted (api-not-found): That request is no longer here."

        assertNull(sentenceForAGoneCard(CARD.id, null, sentence), "whether the card left is not known: nothing is said")
        assertEquals(sentence, sentenceForAGoneCard(CARD.id, emptyList(), sentence))
    }

    @Test
    fun `the sentence of a gone card is not hidden behind an older error of the page`() {
        val gone = "Not saved: that request is no longer here."

        assertEquals(gone, conversationPageError(goneCard = gone, feedback = "Stopping failed earlier.", picker = null, preview = null))
        // Without one, the page's order is what it was.
        assertEquals("Stopping failed earlier.", conversationPageError(null, "Stopping failed earlier.", "The image could not be read.", "The preview link is offline"))
        assertEquals("The image could not be read.", conversationPageError(null, null, "The image could not be read.", "The preview link is offline"))
        assertEquals("The preview link is offline", conversationPageError(null, null, null, "The preview link is offline"))
        assertNull(conversationPageError(null, null, null, null))
    }

    @Test
    fun `a prompt a screen keeps open is one whose card is still in the list`() {
        val prompt = InboxDecisionItem.from(CARD) as InboxDecisionItem.SecretPrompt
        val anotherCard = listOf(InboxDecisionItem.from(CARD.copy(id = "secret:OTHER")))

        assertSame(prompt, promptStillAsked(prompt, listOf(prompt)), "refused, and the card is still there: the prompt stays open")
        assertNull(promptStillAsked(prompt, anotherCard), "the card left: its prompt closes")
        assertNull(promptStillAsked(null, anotherCard), "nothing was open")
    }

    private companion object {
        val CARD = InboxItem(
            id = "secret:GITHUB_TOKEN",
            kind = "secret",
            title = "Nova asks for a secret: GITHUB_TOKEN",
            detail = "To push to the repository",
            decision = true,
            actions = listOf("save", "dismiss"),
            stepUpRequired = true,
            agentName = "Nova",
            secret = InboxSecret(name = "GITHUB_TOKEN", description = "A token that may push to the repository"),
        )
    }
}
