package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.contract.InboxDecisionItem.ToolApproval
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.*
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import kotlinx.serialization.encodeToString
import java.io.IOException
import java.net.URLEncoder

/** Live reads and interventions. Never enqueue a batch, a stop or a resume for later replay. */
class WorkspaceActions internal constructor(
    private val transport: () -> ApiTransport?,
    private val headers: () -> Map<String, String>,
    private val resumeProof: suspend (String) -> StepUpProof,
    private val removeAllowed: (Set<String>) -> Unit,
) {
    private val json = LumenBoxJson.default

    private fun segment(id: String): String {
        require(id.isNotBlank() && id != "." && id != "..")
        return URLEncoder.encode(id, "UTF-8").replace("+", "%20")
    }

    private suspend inline fun <reified T> request(path: String, body: String? = null): T {
        val api = transport() ?: throw IOException()
        val response = api.send(TransportRequest(
            method = if (body == null) "GET" else "POST",
            path = "/api/v1/$path",
            headers = headers(),
            body = body?.toByteArray(),
        ))
        if (response.statusCode !in 200..299) {
            ApiErrorEnvelope.inBody(response.body)?.let { throw ApiEnvelopeException(response.statusCode, it) }
            throw IOException()
        }
        return json.decodeFromString<T>(response.body.decodeToString())
    }

    suspend fun me(): Me = request("me")
    suspend fun boxes(): BoxList = request("boxes")
    suspend fun routines(): RoutinePage = request("routines")
    suspend fun runs(id: String, extended: Boolean = false): RoutineRunPage =
        request("routines/${segment(id)}/runs" + if (extended) "?limit=100" else "")
    suspend fun runMessages(id: String, cursor: String? = null): MessagePage {
        val query = cursor?.let { "?cursor=${segment(it)}" }.orEmpty()
        val page = request<MessagePage>("conversations/${segment(id)}/messages$query")
        check(page.items.all { it.conversationId == id })
        return page
    }

    suspend fun events(cursor: String? = null): EventPage =
        request("event-ledger" + (cursor?.let { "?cursor=${segment(it)}" } ?: ""))

    suspend fun agent(id: String): Agent = request("agents/${segment(id)}")
    suspend fun changePause(id: String, resume: Boolean): AgentPauseAck {
        val target = "agents/${segment(id)}"
        return if (resume) {
            request("$target/resume", json.encodeToString(AgentResumeRequest(resumeProof(id))))
        } else {
            request("$target/pause", "{}")
        }
    }

    suspend fun forks(conversationId: String): ForkList {
        val list = request<ForkList>("conversations/${segment(conversationId)}/forks")
        return list.copy(items = list.items.sortedByDescending { it.updatedAt.toInstant() })
    }
    suspend fun fork(id: String): Fork = request("forks/${segment(id)}")
    suspend fun stopFork(id: String): ForkCancelled = request("forks/${segment(id)}/cancel", "{}")

    suspend fun diagnostics(): PushDiagnostics = request("devices/self/push/diagnostics")
    suspend fun testPush(): PushDispatch = request("devices/self/push/test", "{}")

    suspend fun receipts(since: Long): InboxReceiptPage = request("inbox/receipts?since=$since")

    suspend fun allowOnce(approvals: List<ToolApproval>): InboxAllowResult {
        require(approvals.size in 1..BATCH_LIMIT && approvals.distinctBy { it.id }.size == approvals.size)
        val items = approvals.map {
            require(eligible(it))
            InboxAllowItem(it.id, requireNotNull(it.wire.approval?.fingerprint), "once")
        }
        val result = request<InboxAllowResult>("inbox/allow", json.encodeToString(InboxAllowRequest(items)))
        check(result.results.map { it.id } == items.map { it.id })
        val allowed = result.results.filter { it.outcome == "allowed" }.map { it.id }.toSet()
        if (allowed.isNotEmpty()) removeAllowed(allowed)
        return result
    }

    companion object {
        const val BATCH_LIMIT = 50
        fun eligible(item: ToolApproval) = item.isDecision && !item.stepUpRequired && item.may("allow") &&
            "once" in item.scopes && !item.wire.approval?.fingerprint.isNullOrBlank()
    }
}
