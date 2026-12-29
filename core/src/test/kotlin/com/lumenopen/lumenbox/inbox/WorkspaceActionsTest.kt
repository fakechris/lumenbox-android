package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.approvalItem
import com.lumenopen.lumenbox.approvalView
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.InboxAllowRequest
import com.lumenopen.lumenbox.generated.models.StepUpProof
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WorkspaceActionsTest {
    private val calls = mutableListOf<TransportRequest>()
    private val removed = mutableListOf<String>()
    private val signed = mutableListOf<String>()
    private val at = "2026-12-01T02:03:04Z"

    private fun api(reply: (TransportRequest) -> String) = WorkspaceActions(
        transport = { ApiTransport { request ->
            calls += request
            TransportResponse(200, body = reply(request).toByteArray())
        } },
        headers = { mapOf("Accept-Language" to "zh") },
        resumeProof = { signed += it; StepUpProof("device", "proof") },
        removeAllowed = { removed += it },
    )

    @Test
    fun `latest fork update wins regardless of creation order or UTC offset`() = runTest {
        fun fork(id: String, updated: String) = """
            {"id":"$id","conversationId":"child","parentConversationId":"c","agentId":"ada",
             "title":"task","brief":"test","status":"done","startedAt":"$at","updatedAt":"$updated"}
        """
        val api = api {
            val older = fork("old", "2026-12-10T10:00:00+08:00")
            val newer = fork("new", "2026-12-10T03:00:00Z")
            """{"items":[$older,$newer],"total":2,"done":2,"active":0}"""
        }
        assertEquals(listOf("new", "old"), api.forks("c").items.map { it.id })
    }

    @Test
    fun `batch binds each approval to its displayed fingerprint and keeps refusals`() = runTest {
        val api = api {
            assertEquals("/api/v1/inbox/allow", it.path)
            val body = LumenBoxJson.default.decodeFromString(InboxAllowRequest.serializer(), it.body!!.decodeToString())
            assertEquals(listOf("a", "b"), body.items.map { row -> row.id })
            assertEquals(listOf("one", "two"), body.items.map { row -> row.fingerprint })
            assertTrue(body.items.all { row -> row.scope == "once" })
            """{"at":"$at","results":[{"id":"a","outcome":"allowed"},{"id":"b","outcome":"refused","refusal":"changed"}]}"""
        }
        val row = approvalItem(stepUpRequired = false)
        val first = approvalView(row.copy(id = "a", approval = row.approval!!.copy(fingerprint = "one")))
        val second = approvalView(row.copy(id = "b", approval = row.approval!!.copy(fingerprint = "two")))
        for (invalid in listOf(
            listOf(first, first), listOf(approvalView(row)), listOf(first.copy(wire = first.wire.copy(stepUpRequired = true))),
            listOf(first.copy(wire = first.wire.copy(actions = listOf("deny")))),
            (1..51).map { first.copy(wire = first.wire.copy(id = it.toString())) },
        )) {
            assertTrue(runCatching { api.allowOnce(invalid) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(calls.isEmpty())
        assertEquals("changed", api.allowOnce(listOf(first, second)).results.last().refusal)
        assertEquals(listOf("a"), removed)
    }

    @Test
    fun `pause and resume only sign the resume with the original agent id`() = runTest {
        val api = api {
            val resume = it.path.endsWith("/resume")
            assertEquals("POST", it.method)
            assertEquals("zh", it.headers["Accept-Language"])
            val body = it.body!!.decodeToString()
            if (resume) assertTrue(body.contains("stepUp")) else assertEquals("{}", body)
            """{"agentId":"a/b","outcome":"unchanged","paused":${!resume},"at":"$at"}"""
        }
        assertTrue(api.changePause("a/b", false).paused)
        assertTrue(signed.isEmpty())
        assertFalse(api.changePause("a/b", true).paused)
        assertEquals(listOf("a/b"), signed)
        assertEquals(listOf("/api/v1/agents/a%2Fb/pause", "/api/v1/agents/a%2Fb/resume"), calls.map { it.path })
    }

    @Test
    fun `run history, event cursor, sandbox warning, receipts and push read live wire shapes`() = runTest {
        val api = api {
            when (it.path) {
                "/api/v1/routines/check%40box/runs", "/api/v1/routines/check%40box/runs?limit=100" ->
                    """{"routineId":"check@box","doneMeans":"ended","items":[{"startedAt":"$at","outcome":"failed","conversationId":"chat"}],"failures":1}"""
                "/api/v1/event-ledger?cursor=a%2Bb" -> """{"items":[],"nextCursor":"more"}"""
                "/api/v1/boxes" ->
                    """{"items":[{"id":"box","name":"Desk","state":"ready","handedFrom":{"name":"Test","at":"$at","signIns":"uncleared"}}]}"""
                "/api/v1/inbox/receipts?since=12" ->
                    """{"items":[],"durableSeq":15,"hasMore":false,"reset":true}"""
                "/api/v1/devices/self/push/diagnostics" ->
                    """{"deviceId":"demo","pushOn":true,"registered":false,"items":[]}"""
                "/api/v1/devices/self/push/test" -> {
                    assertEquals("POST", it.method)
                    """{"at":"$at","outcome":"unregistered","reason":"Not registered"}"""
                }
                "/api/v1/conversations/c/forks" -> """{"items":[],"total":0,"active":0,"done":0}"""
                "/api/v1/forks/f/cancel" -> """{"id":"f","status":"cancelled","stopped":true,"at":"$at"}"""
                else -> error(it.path)
            }
        }
        assertEquals("chat", api.runs("check@box").items.single().conversationId)
        api.runs("check@box", extended = true)
        assertTrue(calls.last().path.endsWith("?limit=100"))
        assertEquals("more", api.events("a+b").nextCursor)
        assertEquals("uncleared", api.boxes().items.single().handedFrom?.signIns)
        assertTrue(api.receipts(12).reset)
        assertFalse(api.diagnostics().registered)
        assertEquals("Not registered", api.testPush().reason)
        assertTrue(api.forks("c").items.isEmpty())
        assertTrue(api.stopFork("f").stopped)
    }
}
