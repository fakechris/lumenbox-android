package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.generated.models.DecisionAck
import com.lumenopen.lumenbox.generated.models.InboxAnswer
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.generated.models.WorkDecision
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.questionItem
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.OffsetDateTime

/**
 * A decision made on a task's detail (`INV-2762`), where no inbox item is taken off the list: it
 * goes where a decision made on an inbox item goes, and when the server refuses it the refusal is
 * its own sentence — shown as it is — and is not left to be sent again.
 */
class WorkDecisionTest {
    private val askedAt = OffsetDateTime.parse("2026-12-07T10:00:00Z")
    private val refusedSentence = "这个任务下面还有在跑的子任务，现在停不了。"

    private fun store(tmpDir: File): InstallationStore = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store")).also { store ->
        store.addConnection(
            InstallationConnection(
                id = "org-a",
                connId = "c_a",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Roster Corp",
                serverOriginOrRelayUrl = "https://a.lumenbox.example",
            ),
        )
    }

    private fun inboxPage(): ByteArray = LumenBoxJson.default.encodeToString(
        InboxPage.serializer(),
        InboxPage(items = listOf(questionItem(id = "question:q_1", title = "Which region?"))),
    ).toByteArray(StandardCharsets.UTF_8)

    private fun ack(): ByteArray = LumenBoxJson.default.encodeToString(
        DecisionAck.serializer(),
        DecisionAck(id = "wrk_7", outcome = "done", at = askedAt),
    ).toByteArray(StandardCharsets.UTF_8)

    private fun posts(requests: List<TransportRequest>): TransportRequest = requests.single { it.method == "POST" }

    private fun decisionSent(post: TransportRequest): WorkDecision =
        LumenBoxJson.default.decodeFromString(WorkDecision.serializer(), post.body!!.toString(StandardCharsets.UTF_8))

    @Test
    fun `a decision made on the task's detail goes to the work and takes nothing off the inbox`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-work-decision").toFile()
        try {
            val store = store(tmpDir)
            val requests = mutableListOf<TransportRequest>()
            val transport = ApiTransport { request ->
                requests += request
                when (request.method) {
                    "GET" -> TransportResponse(200, mapOf("etag" to "\"etag-w\""), inboxPage())
                    else -> TransportResponse(200, emptyMap(), ack())
                }
            }
            val coordinator = NeedsYouInboxCoordinator(connectionId = "org-a", store = store, transportProvider = { transport })
            coordinator.refreshInbox()

            assertTrue(coordinator.decideWork("wrk_7", WorkResolutionKind.COUNT_AS_DONE, note = "Shipped and seen"))

            val post = posts(requests)
            assertEquals("/api/v1/work/wrk_7/decisions", post.path)
            val decision = decisionSent(post)
            assertEquals("done", decision.decision)
            assertEquals("Shipped and seen", decision.note)
            assertNull(decision.until)
            assertEquals(listOf("question:q_1"), coordinator.readCachedItems().map { it.id })
            assertEquals(0, store.openOfflineStore("org-a").pendingOutboundCount())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `put-off carries the time asked for and stop carries none`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-work-decision-times").toFile()
        try {
            val store = store(tmpDir)
            val requests = mutableListOf<TransportRequest>()
            val transport = ApiTransport { request ->
                if (request.method == "POST") requests += request
                TransportResponse(200, emptyMap(), ack())
            }
            val coordinator = NeedsYouInboxCoordinator(connectionId = "org-a", store = store, transportProvider = { transport })

            coordinator.decideWork("wrk_7", WorkResolutionKind.PUT_OFF, until = "2026-12-08T09:00:00Z")
            coordinator.decideWork("wrk_7", WorkResolutionKind.STOP)

            val putOff = decisionSent(requests[0])
            assertEquals("put-off", putOff.decision)
            assertEquals(OffsetDateTime.parse("2026-12-08T09:00:00Z"), putOff.until)
            val stop = decisionSent(requests[1])
            assertEquals("stop", stop.decision)
            assertNull(stop.until)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `the server's refusal comes back as itself, its sentence whole, and is not left to be sent again`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-work-decision-refused").toFile()
        try {
            val store = store(tmpDir)
            var posts = 0
            val transport = ApiTransport { request ->
                if (request.method == "POST") {
                    posts += 1
                    TransportResponse(
                        409,
                        emptyMap(),
                        """{"code":"decision-refused","error":"$refusedSentence"}""".toByteArray(StandardCharsets.UTF_8),
                    )
                } else {
                    TransportResponse(200, mapOf("etag" to "\"etag-w\""), inboxPage())
                }
            }
            val coordinator = NeedsYouInboxCoordinator(connectionId = "org-a", store = store, transportProvider = { transport })
            coordinator.refreshInbox()

            val refused = assertThrows(WorkDecisionRefusedException::class.java) {
                runBlocking { coordinator.decideWork("wrk_7", WorkResolutionKind.STOP) }
            }

            assertEquals(refusedSentence, refused.reason)
            assertEquals(409, refused.statusCode)
            assertEquals(0, store.openOfflineStore("org-a").pendingOutboundCount())
            // Nothing asks for it again.
            assertEquals(0, coordinator.flushPendingDecisions())
            assertEquals(1, posts)
            assertEquals(listOf("question:q_1"), coordinator.readCachedItems().map { it.id })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `another error is not mistaken for a refusal`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-work-decision-error").toFile()
        try {
            val store = store(tmpDir)
            val transport = ApiTransport { request ->
                if (request.method == "POST") {
                    TransportResponse(409, emptyMap(), """{"code":"stale-decision","error":"Gone"}""".toByteArray(StandardCharsets.UTF_8))
                } else {
                    TransportResponse(200, mapOf("etag" to "\"etag-w\""), inboxPage())
                }
            }
            val coordinator = NeedsYouInboxCoordinator(connectionId = "org-a", store = store, transportProvider = { transport })

            val error = assertThrows(ApiEnvelopeException::class.java) {
                runBlocking { coordinator.decideWork("wrk_7", WorkResolutionKind.STOP) }
            }

            assertEquals("stale-decision", error.envelope.code)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `offline the decision waits for the network`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-work-decision-offline").toFile()
        try {
            val store = store(tmpDir)
            val coordinator = NeedsYouInboxCoordinator(connectionId = "org-a", store = store, transportProvider = { null })

            assertFalseSent(coordinator.decideWork("wrk_7", WorkResolutionKind.STOP))
            assertEquals(1, store.openOfflineStore("org-a").pendingOutboundCount())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a thing that offers dismiss is put aside as read`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-dismiss").toFile()
        try {
            val store = store(tmpDir)
            val requests = mutableListOf<TransportRequest>()
            val transport = ApiTransport { request ->
                if (request.method == "POST") requests += request
                TransportResponse(200, emptyMap(), ack())
            }
            val coordinator = NeedsYouInboxCoordinator(connectionId = "org-a", store = store, transportProvider = { transport })

            assertTrue(coordinator.dismissItem(dockItem("flagged:fl_1", kind = "flagged", actions = listOf("dismiss"))))

            val post = posts(requests)
            assertEquals("/api/v1/inbox/flagged%3Afl_1/answer", post.path)
            val answer = LumenBoxJson.default.decodeFromString(InboxAnswer.serializer(), post.body!!.toString(StandardCharsets.UTF_8))
            assertEquals("dismiss", answer.action)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a kind this phone knows by name only is answered with words, like a question`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-answer-in-place").toFile()
        try {
            val store = store(tmpDir)
            val requests = mutableListOf<TransportRequest>()
            val transport = ApiTransport { request ->
                if (request.method == "POST") requests += request
                TransportResponse(200, emptyMap(), ack())
            }
            val coordinator = NeedsYouInboxCoordinator(connectionId = "org-a", store = store, transportProvider = { transport })
            val item = dockItem("org-knowledge:ok_1", kind = "org-knowledge", actions = listOf("answer"))

            assertTrue(item is com.lumenopen.lumenbox.contract.InboxDecisionItem.Other)
            coordinator.answer(item, "  Confirmed  ")

            val post = posts(requests)
            assertEquals("/api/v1/inbox/org-knowledge%3Aok_1/answer", post.path)
            val answer = LumenBoxJson.default.decodeFromString(InboxAnswer.serializer(), post.body!!.toString(StandardCharsets.UTF_8))
            assertEquals("answer", answer.action)
            assertEquals("Confirmed", answer.text)
            // A question still goes the same way it did.
            coordinator.answerQuestion(dockItem("question:q_1", kind = "question") as com.lumenopen.lumenbox.contract.InboxDecisionItem.Question, "ap-east-1")
            assertEquals("/api/v1/inbox/question%3Aq_1/answer", requests.last().path)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a thing that does not offer dismiss is not put aside`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-dismiss-refused").toFile()
        try {
            val coordinator = NeedsYouInboxCoordinator(
                connectionId = "org-a",
                store = store(tmpDir),
                transportProvider = { ApiTransport { TransportResponse(500) } },
            )

            val refused = assertThrows(InboxRefusedException::class.java) {
                runBlocking { coordinator.dismissItem(dockItem("flagged:fl_1", kind = "flagged", actions = emptyList())) }
            }

            assertEquals(InboxRefusal.DISMISS_NOT_OFFERED, refused.reason)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private fun assertFalseSent(sent: Boolean) {
        assertTrue(!sent, "offline: not sent now")
    }
}
