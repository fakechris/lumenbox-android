package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.approvalItem
import com.lumenopen.lumenbox.approvalView
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApprovalGrantScope
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ApprovalReceiptsTest {
    @TempDir lateinit var root: File
    private val store by lazy { InstallationStore(InMemoryKeyStoreVault(), root) }
    private val item = approvalView(approvalItem(stepUpRequired = false).copy(conversationId = "thread"))
    private val allow = ToolApprovalDecision.Allow(ApprovalGrantScope.ONCE)
    private var outcome: String? = null
    private var posts = 0
    private var revoked = false
    private val transport = ApiTransport { req ->
        fun ok(body: String) = TransportResponse(200, emptyMap(), body.toByteArray())
        when {
            req.method == "POST" -> {
                posts++
                outcome = if (req.body!!.decodeToString().contains("deny")) "denied" else "allowed"
                ok("""{"id":"ap-1","at":"2026-11-28T10:00:00Z","outcome":"$outcome"}""")
            }
            req.path.startsWith("/api/v1/inbox/receipts") -> when {
                revoked -> TransportResponse(401, emptyMap(), """{"code":"access-removed","error":"removed"}""".toByteArray())
                req.path.endsWith("since=0") -> ok("""{"items":[],"durableSeq":7,"hasMore":true,"reset":true}""")
                outcome == null -> ok("""{"items":[],"durableSeq":7,"hasMore":false,"reset":false}""")
                else -> ok("""{"items":[{"id":"receipt","kind":"approval","itemId":"approval:ap-1","outcome":"$outcome",
                    "by":{"kind":"person","name":"Private name"},"at":"2026-11-28T10:00:00Z"}],
                    "durableSeq":8,"hasMore":false,"reset":false}""")
            }
            else -> ok(LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(listOf(item.wire))))
        }
    }

    private fun phone(id: String, api: () -> ApiTransport? = { transport }): NeedsYouInboxCoordinator {
        if (store.findById(id) == null) {
            store.addConnection(InstallationConnection(id, "session-$id", InstallationConnection.Kind.ORGANISATION,
                "Team $id", "https://approval.example.invalid"))
        }
        return NeedsYouInboxCoordinator(id, store, api)
    }

    @Test
    fun knownHostApprovalIsSummarizedWithoutChangingRoleOrGuessingUnknownArguments() {
        val raw = """Ada: CreateAgent — {"name":"Ops","role":"Run ops / 原文"}"""
        val approval = item.wire.approval!!.copy(action = "create a new agent with its own tools", description = raw)
        val wire = item.wire.copy(
            agentName = "Ada", approval = approval,
            deadline = java.time.OffsetDateTime.parse("2026-12-26T08:48:22Z"),
            ifIgnored = "With no answer it expires at 2026-12-26 08:48Z; nothing is done.",
        )
        assertEquals(CreatedAgent("Ops", "Run ops / 原文"), approvalView(wire).createdAgent())
        assertTrue(approvalView(wire).expiresWithoutAction())
        assertFalse(approvalView(wire.copy(ifIgnored = "Continue")).expiresWithoutAction())
        assertNull(approvalView(wire.copy(approval = approval.copy(action = null))).createdAgent())
        for (body in listOf("""{"name":"A","name":"B"}""", """{"name":"Ops","tools":["delete"]}""", "{")) {
            assertNull(approvalView(wire.copy(approval = approval.copy(description = "Ada: CreateAgent — $body"))).createdAgent())
        }
    }

    @Test
    fun remoteRefusalWinsOverQueuedAllowAndLaterStalePages() = runTest {
        var online = true
        val first = phone("first")
        val second = phone("second") { if (online) transport else null }
        first.refreshInbox()
        val previous = second.refreshInbox()
        online = false
        assertFalse(second.submitToolApproval(item, allow))
        assertEquals(ApprovalStatus.WAITING, second.approvals.notices.value[item.id]?.status)
        assertTrue(first.submitToolApproval(item, ToolApprovalDecision.Deny()))
        online = true
        second.flushPendingDecisions()
        assertTrue(second.reconcileApprovals(previous).isEmpty())
        val notice = second.approvals.notices.value.getValue(item.id)
        assertEquals(ApprovalStatus.DENIED, notice.status)
        assertEquals("thread", notice.conversationId)
        assertEquals("Private name", notice.handledBy)
        assertEquals(item.description, notice.subject)
        assertEquals("DENIED", store.openOfflineStore("second").getText(APPROVAL_RESULTS, item.id))
        assertEquals(0, store.openOfflineStore("second").pendingOutboundCount())
        val restarted = phone("second")
        assertTrue(restarted.refreshInbox().isEmpty())
        assertFalse(restarted.submitToolApproval(item, allow))
        assertEquals(0, store.findById("second")!!.needsYouCount)
        assertEquals(1, posts)
        assertEquals(listOf(item), phone("unrelated").refreshInbox())
    }

    @Test
    fun latePageCannotRestoreRemoteAllowOrBadge() = runTest {
        val a = phone("a")
        val b = phone("b")
        a.refreshInbox()
        val previous = b.refreshInbox()
        val held = CompletableDeferred<Unit>()
        val reading = CompletableDeferred<Unit>()
        val late = async {
            b.refreshInbox(ApiTransport { request ->
                reading.complete(Unit)
                held.await()
                transport.send(request)
            })
        }
        reading.await()
        a.submitToolApproval(item, allow)
        assertTrue(b.reconcileApprovals(previous).isEmpty())
        held.complete(Unit)
        assertTrue(late.await().isEmpty())
        assertEquals(ApprovalStatus.ALLOWED, b.approvals.notices.value[item.id]?.status)
        assertEquals(0, store.findById("b")!!.needsYouCount)
        assertFalse(b.submitToolApproval(item, ToolApprovalDecision.Deny()))
        assertEquals(1, posts)
    }

    @Test
    fun oneSubmissionAcrossEntrancesAndNoGuessFromAnEmptyAck() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val b = phone("b") {
            ApiTransport {
                posts++
                started.complete(Unit)
                release.await()
                TransportResponse(200)
            }
        }
        val sending = async { b.submitToolApproval(item, allow) }
        started.await()
        assertEquals(ApprovalStatus.SUBMITTING, b.approvals.notices.value[item.id]?.status)
        assertFalse(b.submitToolApproval(item, ToolApprovalDecision.Deny()))
        release.complete(Unit)
        sending.await()
        assertEquals(ApprovalStatus.UNKNOWN, b.approvals.notices.value[item.id]?.status)
        assertEquals(1, posts)
    }

    @Test
    fun revokedReceiptReadClearsFeedbackAndStopsReplay() = runTest {
        val b = phone("b")
        b.submitToolApproval(item, allow)
        revoked = true
        val failure = runCatching { b.reconcileApprovals(listOf(item)) }.exceptionOrNull()
        assertTrue(failure is ApiEnvelopeException && failure.envelope.isAccessRemoved)
        assertTrue(b.approvals.notices.value.isEmpty())
    }
}
