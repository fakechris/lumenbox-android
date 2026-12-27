package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.ConversationStreamEffect
import com.lumenopen.lumenbox.conversation.SseFrame
import com.lumenopen.lumenbox.generated.models.InboxApproval
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.generated.models.Message
import com.lumenopen.lumenbox.generated.models.MessagePage
import com.lumenopen.lumenbox.generated.models.MessageSent
import com.lumenopen.lumenbox.inbox.ApprovalStatus
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.time.OffsetDateTime

class MobileReplayTest {
    @TempDir lateinit var root: File

    @TestFactory
    fun replay() = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/mobile-replay.json")).readText())
        .jsonArray.also { samples ->
            assertEquals(setOf("late-page", "send-reconnect", "remote-approval", "switch-org"),
                samples.map { it.jsonObject.string("name") }.toSet())
        }.mapIndexed { index, sample ->
            val scenario = sample.jsonObject
            val name = scenario.string("name")
            dynamicTest(name) {
                runBlocking {
                    val phone = Phone(this, File(root, index.toString()), scenario.getValue("initial").jsonObject)
                    phone.initialize()
                    val steps = scenario.getValue("steps").jsonArray
                    check(steps.isNotEmpty())
                    steps.forEachIndexed { i, element ->
                        val step = element.jsonObject
                        val event = step.string("event")
                        phone.replay(event, step)
                        val expected = step.getValue("expect").jsonObject
                        check(expected.isNotEmpty())
                        for ((field, value) in expected) {
                            assertEquals(value, phone.visible(field), "$name step ${i + 1} ($event) $field")
                        }
                    }
                    phone.checkFinished()
                }
            }
        }
}

private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
private fun JsonObject.ids(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }
private fun ok(body: String) = TransportResponse(200, emptyMap(), body.encodeToByteArray())
private val at = OffsetDateTime.parse("2026-11-28T10:00:00Z")

private class Phone(private val scope: CoroutineScope, root: File, private val initial: JsonObject) {
    private val store = InstallationStore(InMemoryKeyStoreVault(), root)
    private val org get() = checkNotNull(store.activeInstallationId.value)
    private val conversation = initial["conversation"]?.jsonPrimitive?.content ?: "thread"
    private val inboxes = mutableMapOf<String, NeedsYouInboxCoordinator>()
    private var api = ApiTransport { error("Unexpected request: ${it.path}") }
    private val chats = mutableMapOf<String, ConversationAndBoardCoordinator>()
    private val chat get() = chats.getOrPut(org) {
        ConversationAndBoardCoordinator(org, store, { api }, clock = { at.toInstant() })
    }
    private val inbox get() = inboxes.getValue(org)

    // Model Compose's saved values using the same key as the conversation destination.
    private val drafts = mutableMapOf<String, String>()
    private val draftKey get() = conversationComposerSaveableStateKey(org, conversation)
    private class Held(val finish: String, val gate: CompletableDeferred<Unit>, val read: Deferred<Unit>)
    private var pending: Held? = null

    private fun select(id: String) {
        inboxes.getOrPut(id) {
            store.addConnection(InstallationConnection(id, "session-$id", InstallationConnection.Kind.ORGANISATION,
                "Team $id", "https://replay.example.invalid"))
            NeedsYouInboxCoordinator(id, store, { api })
        }
        store.selectActiveInstallation(id)
    }

    suspend fun initialize() {
        select(initial["org"]?.jsonPrimitive?.content ?: "default")
        initial["draft"]?.let { drafts[draftKey] = it.jsonPrimitive.content }
        if ("messages" in initial) {
            api = messages(initial.ids("messages"))
            chat.refreshConversationMessages(conversation)
        }
        if ("inbox" in initial) inbox.refreshInbox(page(initial.ids("inbox")))
    }

    // Start the real read now, suspending only the response until its matching finish event.
    suspend fun replay(event: String, step: JsonObject) {
        fun hold(response: ApiTransport, read: suspend () -> Unit) {
            check(pending == null)
            val gate = CompletableDeferred<Unit>()
            api = ApiTransport { request ->
                gate.await()
                response.send(request)
            }
            val job = scope.async(start = CoroutineStart.UNDISPATCHED) { read() }
            check(job.isActive)
            pending = Held(event.replaceFirst("request", "finish"), gate, job)
        }

        when (event) {
            "requestOlder" -> hold(messages(step.ids("ids"), older = true)) {
                chat.refreshConversationMessages(conversation, cursor = "older")
            }
            "live" -> {
                val id = step.string("id")
                val frame = SseFrame(data = """{"kind":"message","message":{"id":"$id"}}""")
                assertEquals(ConversationStreamEffect.MESSAGES_CHANGED, chat.applyConversationStreamFrame(conversation, frame))
                api = messages(listOf(id), start = initial.ids("messages").size)
                chat.refreshConversationMessages(conversation)
            }
            "sendThenDisconnect" -> {
                var posted = false
                api = ApiTransport { request ->
                    posted = request.method == "POST" && request.path.endsWith("/messages")
                    throw IOException("Lost response")
                }
                chat.sendMessageWithAttachments(conversation, step.string("text"), explicitClientMessageId = "client")
                check(posted)
            }
            "reconnect" -> {
                api = ApiTransport { request ->
                    when {
                        request.method == "POST" -> ok(LumenBoxJson.default.encodeToString(
                            MessageSent.serializer(), MessageSent(step.string("id"), "client", conversation, at),
                        ))
                        request.path == "/api/v1/me" -> ok("""{"id":"person"}""")
                        else -> messages(emptyList()).send(request)
                    }
                }
                chat.flushPendingConversationsQueue()
            }
            "history" -> {
                api = messages(listOf(step.string("id")), text = step.string("text"))
                chat.refreshConversationMessages(conversation)
            }
            "requestInbox" -> hold(page(step.ids("ids"))) {
                val result = inbox.refreshInbox()
                assertEquals(inbox.readCachedItems(), result)
            }
            "remoteApproved" -> {
                api = receipt(step.string("id"))
                inbox.reconcileApprovals(inbox.readCachedItems())
            }
            "requestReceipts" -> {
                check(org == step.string("org"))
                val id = step.string("id")
                val previous = inbox.refreshInbox(page(listOf(id)))
                hold(receipt(id)) { inbox.reconcileApprovals(previous) }
            }
            "switch" -> select(step.string("org"))
            "edit" -> drafts[draftKey] = step.string("text")
            "finishOlder", "finishInbox", "finishReceipts" -> {
                val held = checkNotNull(pending)
                check(held.finish == event)
                held.gate.complete(Unit)
                held.read.await()
                pending = null
            }
            else -> error("Unknown event: $event")
        }
    }

    fun checkFinished() = check(pending == null)

    fun visible(field: String): JsonElement {
        fun rows() = chat.readCachedMessages(conversation)
        fun strings(values: Collection<String>) = JsonArray(values.map(::JsonPrimitive))
        return when (field) {
            "messages" -> strings(rows().map { it.id })
            "texts" -> strings(rows().map { it.text })
            "delivery" -> JsonPrimitive(if (rows().single().pendingSend) "pending" else "confirmed")
            "inbox" -> strings(inbox.readCachedItems().map { it.id })
            "approved" -> strings(inbox.approvals.notices.value.filterValues { it.status == ApprovalStatus.ALLOWED }.keys)
            "draft" -> JsonPrimitive(drafts[draftKey].orEmpty())
            else -> error("Unknown expectation: $field")
        }
    }

    private fun messages(ids: List<String>, older: Boolean = false, start: Int = 0, text: String? = null) =
        ApiTransport { request ->
            check(request.path.contains("/messages?") && request.path.contains("cursor=older") == older)
            val rows = ids.mapIndexed { index, id ->
                val offset = if (older) index - ids.size + 1 else start + index
                Message(id = id, conversationId = conversation, kind = if (text == null) "agent" else "person",
                    at = at.plusSeconds(offset.toLong()), text = text ?: id)
            }
            ok(LumenBoxJson.default.encodeToString(MessagePage.serializer(), MessagePage(rows)))
        }

    private fun page(ids: List<String>) = ApiTransport {
        val items = ids.map { id ->
            InboxItem(id = id, kind = "approval", title = "Test", detail = "Test", decision = true,
                actions = listOf("allow", "deny"), stepUpRequired = false,
                approval = InboxApproval(id = id.substringAfter(':'), description = "Test", scopes = listOf("once"),
                    requestedAt = at, tier = "self"))
        }
        ok(LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(items)))
    }

    private fun receipt(id: String) = ApiTransport {
        check(it.path.startsWith("/api/v1/inbox/receipts?"))
        ok("""{"items":[{"id":"receipt","kind":"approval","itemId":"$id","outcome":"allowed",
            "by":{"kind":"person","name":"Reviewer"},"at":"$at"}],"durableSeq":1,"hasMore":false,"reset":false}""")
    }
}
