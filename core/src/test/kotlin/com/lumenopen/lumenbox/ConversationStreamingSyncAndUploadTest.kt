package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.ConversationNotFoundException

import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.HttpStatusException
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.conversation.AgentWork
import com.lumenopen.lumenbox.conversation.AttachmentMediaKind
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.ConversationNoiseReducer
import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.conversation.LiveSseConnector
import com.lumenopen.lumenbox.conversation.LocalUploadAttachment
import com.lumenopen.lumenbox.conversation.MarkdownBlock
import com.lumenopen.lumenbox.conversation.MarkdownBlockParser
import com.lumenopen.lumenbox.conversation.PendingMessageDelivery
import com.lumenopen.lumenbox.conversation.PendingUploadProblem
import com.lumenopen.lumenbox.conversation.SseFrame
import com.lumenopen.lumenbox.conversation.VirtualizedChatTimelineItem
import com.lumenopen.lumenbox.conversation.toDomain
import com.lumenopen.lumenbox.conversation.WorkStateKind
import com.lumenopen.lumenbox.generated.models.CardAction
import com.lumenopen.lumenbox.generated.models.ApprovalDecision
import com.lumenopen.lumenbox.generated.models.ChangeRecord
import com.lumenopen.lumenbox.generated.models.Changes
import com.lumenopen.lumenbox.generated.models.Conversation
import com.lumenopen.lumenbox.generated.models.ConversationPage
import com.lumenopen.lumenbox.generated.models.Deliverable
import com.lumenopen.lumenbox.generated.models.DeliverableRef
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.generated.models.Message
import com.lumenopen.lumenbox.generated.models.MessagePage
import com.lumenopen.lumenbox.generated.models.MessageSent
import com.lumenopen.lumenbox.generated.models.StartSidechat
import com.lumenopen.lumenbox.generated.models.Board
import com.lumenopen.lumenbox.generated.models.BoardColumn
import com.lumenopen.lumenbox.generated.models.SendMessage
import com.lumenopen.lumenbox.generated.models.TurnStop
import com.lumenopen.lumenbox.generated.models.Upload
import com.lumenopen.lumenbox.generated.models.WorkChange
import com.lumenopen.lumenbox.generated.models.WorkChangePage
import com.lumenopen.lumenbox.generated.models.WorkPage
import com.lumenopen.lumenbox.generated.models.Agent
import com.lumenopen.lumenbox.generated.models.Work
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.ToolApprovalDecision
import com.lumenopen.lumenbox.relay.DuplexRelayStream
import com.lumenopen.lumenbox.relay.HostMuxHandlers
import com.lumenopen.lumenbox.relay.NoiseCipherState
import com.lumenopen.lumenbox.relay.NoiseTransportSession
import com.lumenopen.lumenbox.relay.RelayMux
import com.lumenopen.lumenbox.relay.StreamTarget
import com.lumenopen.lumenbox.relay.VirtualHttpRequest
import com.lumenopen.lumenbox.relay.VirtualHttpResponse
import com.lumenopen.lumenbox.relay.VirtualStreamRequest
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.OutboundActionDraft
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.EncryptedRelayTransport
import com.lumenopen.lumenbox.transport.SendTracing
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.cert.CertificateException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.net.ssl.SSLHandshakeException

/**
 * Conversations, the change ledger, uploads and the board, as the contract says they go
 * (`docs/110 §2`): the ledger names what changed and the content is read separately; the words
 * shown live are replaced by the record's once the turn is over.
 */
class ConversationStreamingSyncAndUploadTest {
    private val json = LumenBoxJson.default
    private fun at(seconds: Long): OffsetDateTime = OffsetDateTime.ofInstant(Instant.ofEpochSecond(seconds), ZoneOffset.UTC)
    private fun <T> ok(serializer: KSerializer<T>, value: T): TransportResponse =
        TransportResponse(200, mapOf("content-type" to "application/json"), json.encodeToString(serializer, value).toByteArray(StandardCharsets.UTF_8))

    /** The same answer from a host behind the relay. */
    private fun <T> virtual(serializer: KSerializer<T>, value: T): VirtualHttpResponse =
        VirtualHttpResponse(status = 200, headers = mapOf("content-type" to "application/json"), body = ok(serializer, value).body)

    private fun connection(id: String, kind: InstallationConnection.Kind, origin: String) = InstallationConnection(
        id = id,
        connId = "c_$id",
        kind = kind,
        displayName = id,
        serverOriginOrRelayUrl = origin,
    )

    private fun agentMessage(id: String, conversationId: String, text: String, at: Long): Message =
        Message(id = id, conversationId = conversationId, kind = "agent", at = at(at), text = text)

    private fun work(
        id: String,
        title: String,
        state: String,
        waitsOnMe: Boolean = false,
        deliverableIds: List<String> = emptyList(),
        updatedAt: Long = 1_764_276_000L,
    ): Work = Work(
        id = id,
        title = title,
        state = state,
        topLevelId = id,
        waitsOnMe = waitsOnMe,
        deliverableIds = deliverableIds,
        createdAt = at(updatedAt - 60),
        updatedAt = at(updatedAt),
        agentId = "ag_1",
        agentName = "Builder",
    )

    private fun deliverable(id: String, workId: String, name: String, link: String, expiresAt: OffsetDateTime): Deliverable = Deliverable(
        id = id,
        workId = workId,
        name = name,
        mimeType = "application/pdf",
        sizeBytes = 24_576,
        sha256 = "a".repeat(64),
        at = at(1_764_276_000L),
        url = "/api/v1/deliverables/$id/content?link=$link",
        urlExpiresAt = expiresAt,
    )

    private fun change(seq: Long, type: String, id: String, op: String = "upsert", conversationId: String? = null, workId: String? = null): ChangeRecord =
        ChangeRecord(seq = seq, at = at(seq), type = type, id = id, op = op, conversationId = conversationId, workId = workId)

    // ---- 1. A conversation's live stream ----

    @Test
    fun `sidechat sends only the cutoff and new question and reconciles the returned thread once`() = runTest {
        val directory = Files.createTempDirectory("sidechat").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), directory)
            store.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            val point = "a".repeat(32)
            val id = "question-1"
            var attempts = 0
            val transport = ApiTransport { request ->
                when (request.path) {
                    "/api/v1/conversations/main/messages?limit=100" -> ok(MessagePage.serializer(), MessagePage(listOf(
                        agentMessage("source", "main", "History", 1).copy(sidePoint = point),
                        agentMessage("later", "main", "Not background", 2),
                    )))
                    "/api/v1/conversations/main/sidechats" -> {
                        assertEquals("POST", request.method)
                        if (request.idempotencyKey == "missing-id") return@ApiTransport TransportResponse(404)
                        assertEquals(id, request.idempotencyKey)
                        val body = checkNotNull(request.body).decodeToString()
                        assertEquals(setOf("clientMessageId", "sidePoint", "text"), json.parseToJsonElement(body).jsonObject.keys)
                        assertEquals(StartSidechat(sidePoint = point, text = "Why?", clientMessageId = id),
                            json.decodeFromString(StartSidechat.serializer(), body))
                        if (++attempts == 1) throw IOException("Lost receipt")
                        ok(MessageSent.serializer(), MessageSent("receipt", id, "side", at(3)))
                    }
                    "/api/v1/conversations/side/messages?limit=100" -> ok(MessagePage.serializer(), MessagePage(listOf(
                        Message("row", "side", "person", text = "Why?", sentIds = listOf("receipt"), at = at(3)),
                    )))
                    else -> error(request.path)
                }
            }
            val coordinator = ConversationAndBoardCoordinator("org", store, { transport })
            coordinator.refreshConversationMessages("main")
            suspend fun start(key: String) = coordinator.startSidechat("main", point, "Why?", key)
            assertTrue(runCatching { start("missing-id") }.exceptionOrNull() is ConversationNotFoundException)
            assertTrue(runCatching { start(id) }.exceptionOrNull() is IOException)
            assertTrue(coordinator.readCachedMessages("main").all { it.sidechats.isEmpty() })
            assertEquals("side", start(id))
            assertEquals("side", start(id))
            val main = coordinator.readCachedMessages("main")
            assertEquals("side", main.first().sidechats.single().conversationId)
            assertTrue(main.last().sidechats.isEmpty())
            assertEquals("Why?", coordinator.readCachedMessages("side").single().text)
            assertEquals("row", coordinator.refreshConversationMessages("side").single().id)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `only a successful empty load shows a conversation empty state`() {
        assertFalse(ConversationLoad.Loading.showsEmpty(0))
        assertFalse(ConversationLoad.Failed.showsEmpty(0))
        assertFalse(ConversationLoad.Offline.showsEmpty(0))
        assertFalse(ConversationLoad.StreamDisconnected.showsEmpty(0))
        assertFalse(ConversationLoad.Missing.showsEmpty(0))
        assertTrue(ConversationLoad.Loaded.showsEmpty(0))
        assertFalse(ConversationLoad.Loaded.showsEmpty(1))
    }

    @Test
    fun `opening a missing conversation is distinct from an empty message page`() = runTest {
        val directory = Files.createTempDirectory("lumenbox-missing-conversation").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), directory)
            store.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            val coordinator = ConversationAndBoardCoordinator("org", store, {
                ApiTransport { request ->
                    if (request.path.startsWith("/api/v1/conversations/missing/messages?")) {
                        TransportResponse(404, emptyMap(), """{"code":"api-not-found","error":"no such thing","requestId":"r"}""".toByteArray())
                    } else {
                        ok(MessagePage.serializer(), MessagePage(items = emptyList()))
                    }
                }
            })
            val missing = runCatching { coordinator.refreshConversationMessages("missing", requireConnection = true) }
            assertTrue(missing.exceptionOrNull() is ConversationNotFoundException)
            assertTrue(coordinator.refreshConversationMessages("empty", requireConnection = true).isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `a conversation's live stream shows steps and words as they come, and the record's words once the turn is over`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2257-stream").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, File(tmpDir, "store"))
            store.addConnection(connection("personal-mac", InstallationConnection.Kind.PERSONAL_MAC, "wss://relay.lumenbox.example/ws"))

            val keyClientToHost = ByteArray(32) { (it + 1).toByte() }
            val keyHostToClient = ByteArray(32) { (it + 65).toByte() }
            val phoneSession = NoiseTransportSession(send = NoiseCipherState(keyClientToHost), receive = NoiseCipherState(keyHostToClient))
            val hostSession = NoiseTransportSession(send = NoiseCipherState(keyHostToClient), receive = NoiseCipherState(keyClientToHost))

            val stopRequests = mutableListOf<String>()
            val cardActionRequests = mutableListOf<CardAction>()
            val messageReads = mutableListOf<String>()

            lateinit var clientMux: RelayMux
            lateinit var hostMux: RelayMux

            val words = "## Diagnosis\n```kotlin\nval ok = true\n```"
            val hostHandlers = object : HostMuxHandlers {
                override suspend fun onHttpRequest(req: VirtualHttpRequest, deviceId: String?): VirtualHttpResponse {
                    return when {
                        req.method == "GET" && req.path.startsWith("/api/v1/conversations/conv_alpha/messages") -> {
                            messageReads.add(req.path)
                            virtual(
                                MessagePage.serializer(),
                                MessagePage(
                                    items = listOf(
                                        Message(id = "msg_steps_1", conversationId = "conv_alpha", kind = "steps", at = at(1_764_279_604L), steps = listOf("Searching error codes")),
                                        agentMessage("msg_assistant_1", "conv_alpha", words, 1_764_279_605L),
                                    )
                                ),
                            )
                        }
                        req.method == "POST" && req.path == "/api/v1/conversations/conv_alpha/stop" -> {
                            stopRequests.add(req.path)
                            virtual(TurnStop.serializer(), TurnStop(conversationId = "conv_alpha", stopped = true, at = at(1_764_279_610L)))
                        }
                        req.method == "POST" && req.path == "/api/v1/conversations/conv_alpha/card-actions" -> {
                            cardActionRequests.add(json.decodeFromString(CardAction.serializer(), String(req.body ?: ByteArray(0), StandardCharsets.UTF_8)))
                            virtual(
                                MessageSent.serializer(),
                                MessageSent(messageId = "m_card_1", clientMessageId = "c", conversationId = "conv_alpha", acceptedAt = at(1_764_279_611L)),
                            )
                        }
                        else -> VirtualHttpResponse(404)
                    }
                }

                override suspend fun onOpenStream(
                    req: VirtualStreamRequest,
                    stream: DuplexRelayStream,
                    deviceId: String?,
                ) {
                    assertEquals(StreamTarget.CONVERSATION_STREAM, req.target)
                    assertEquals("/api/v1/conversations/conv_alpha/stream", req.path)
                    // Each event's name is its `kind` and its data a `ConversationEvent`; split mid-line and mid-UTF-8 on purpose.
                    val rawSse = buildString {
                        append(": keep-alive\n\n")
                        append("event: step\ndata: {\"kind\":\"step\",\"step\":{\"phrase\":\"Searching error codes\",\"state\":\"started\"}}\n\n")
                        append("event: step\ndata: {\"kind\":\"step\",\"step\":{\"phrase\":\"Searching error codes\",\"state\":\"ended\",\"ok\":true}}\r\n\r\n")
                        append("event: text\ndata: {\"kind\":\"text\",\"text\":{\"delta\":\"## Diagnosis\\n\"}}\n\n")
                        append("event: text\ndata: {\"kind\":\"text\",\"text\":{\"delta\":\"```kotlin\\nval ok = true\\n```\"}}\n\n")
                        append("event: message\ndata: {\"kind\":\"message\",\"message\":{\"id\":\"msg_assistant_1\"}}\n\n")
                        append("event: added-later\ndata: {\"kind\":\"added-later\"}\n\n")
                        append("event: turn\ndata: {\"kind\":\"turn\",\"turn\":{\"state\":\"ended\"}}\n\n")
                    }
                    val bytes = rawSse.toByteArray(StandardCharsets.UTF_8)
                    var off = 0
                    while (off < bytes.size) {
                        val end = minOf(off + 37, bytes.size)
                        stream.send(bytes.copyOfRange(off, end), binary = false)
                        off = end
                    }
                    stream.close()
                }
            }

            clientMux = RelayMux(role = RelayMux.Role.CLIENT, session = phoneSession, sendWire = { wire -> hostMux.receiveWire(wire) })
            hostMux = RelayMux(
                role = RelayMux.Role.HOST,
                session = hostSession,
                sendWire = { wire -> clientMux.receiveWire(wire) },
                handlers = hostHandlers,
                deviceId = "dev_1",
            )

            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "personal-mac",
                store = store,
                transportProvider = { EncryptedRelayTransport.overMux(clientMux) },
                sseConnectorProvider = { LiveSseConnector.overRelayMux { clientMux } },
            )

            val observedDraftSnapshots = mutableListOf<String>()
            val job = launch {
                coordinator.collectConversationStream("conv_alpha") { draft ->
                    // `(none)`: the live draft is gone, the record's words are in its place.
                    observedDraftSnapshots.add(draft?.let { "${it.toolCalls.size}|${it.responseText}|${it.isRunning}" } ?: "(none)")
                }
            }
            job.join()

            // A step started and ended is one entry in the timeline; the words accumulate as they come.
            assertTrue(observedDraftSnapshots.any { it.startsWith("1|## Diagnosis") }, observedDraftSnapshots.toString())
            assertTrue(observedDraftSnapshots.last() == "(none)", "the live draft is gone once the turn is over and the record is read")
            // Nothing is replayed by the stream: the kept messages are read from `/messages`, once for the
            // message the stream named and once when the turn was over.
            assertEquals(2, messageReads.size)
            assertNull(coordinator.liveTurns.value["conv_alpha"])
            val cachedMsgs = coordinator.readCachedMessages("conv_alpha")
            assertEquals(listOf("msg_steps_1", "msg_assistant_1"), cachedMsgs.map { it.id })
            val msg = cachedMsgs.last()
            assertEquals(words, msg.text)
            assertEquals("assistant", msg.role.rawValue)
            assertEquals("agent", msg.kind)
            assertEquals(1, cachedMsgs.first().toolCalls.size, "a steps message is drawn as what the agent did")
            assertEquals(0L, coordinator.currentDurableSeq(), "an answer of the stream moves no watermark: the ledger does")

            // Verify Markdown block splitting on the committed code-fence message
            val mdBlocks = MarkdownBlockParser.parse(msg.text)
            assertEquals(
                listOf(MarkdownBlock.Heading(2, "Diagnosis"), MarkdownBlock.CodeFence("kotlin", "val ok = true")),
                mdBlocks,
            )

            // A card action names the card by its surfaceId and the action as its A2UI does.
            coordinator.submitShowUiCardAction("conv_alpha", "card_deploy", "ship_canary")
            assertEquals(1, cardActionRequests.size)
            assertEquals("card_deploy", cardActionRequests.single().surfaceId)
            assertEquals("ship_canary", cardActionRequests.single().action)
            assertTrue(cardActionRequests.single().clientMessageId.isNotBlank())

            coordinator.stopConversationTurn("conv_alpha")
            assertEquals(listOf("/api/v1/conversations/conv_alpha/stop"), stopRequests)

            clientMux.close(authenticated = true)
            hostMux.close(authenticated = true)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a durable intermediate reply leaves only the same turn's unsaved suffix in the live bubble`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2660-intermediate").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("inv2660", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            val priorTurnText = "Durable intermediate note."
            val firstChunk = priorTurnText
            val secondChunk = " Another durable chunk."
            val unsavedSuffix = "VALID-PARTIAL"
            var messageReads = 0
            var turnCompleted = false
            val baselineMessage = agentMessage("msg_prior", "conv_alpha", priorTurnText, 1_764_279_602L)
            val firstCheckpoint = agentMessage("msg_intermediate_1", "conv_alpha", firstChunk, 1_764_279_603L)
            val stepsMessage = Message(
                id = "msg_steps_1",
                conversationId = "conv_alpha",
                kind = "steps",
                at = at(1_764_279_604L),
                steps = listOf("Searching error codes"),
            )
            val secondCheckpoint = agentMessage("msg_intermediate_2", "conv_alpha", secondChunk, 1_764_279_605L)
            val finalMessage = agentMessage("msg_final", "conv_alpha", unsavedSuffix, 1_764_279_606L)
            val transport = ApiTransport { req ->
                if (req.path.startsWith("/api/v1/conversations/conv_alpha/messages")) {
                    messageReads += 1
                    val items = when {
                        messageReads == 1 -> listOf(baselineMessage)
                        messageReads == 2 -> listOf(baselineMessage, firstCheckpoint)
                        turnCompleted -> listOf(baselineMessage, firstCheckpoint, stepsMessage, secondCheckpoint, finalMessage)
                        else -> listOf(baselineMessage, firstCheckpoint, stepsMessage, secondCheckpoint)
                    }
                    ok(MessagePage.serializer(), MessagePage(items = items))
                } else {
                    TransportResponse(404)
                }
            }
            val allowTurnEnd = kotlinx.coroutines.CompletableDeferred<Unit>()
            val connector = LiveSseConnector { _, _, _ ->
                kotlinx.coroutines.flow.flow {
                    emit(SseFrame(event = "turn", data = """{"kind":"turn","turn":{"state":"started","turnId":"turn-1"}}"""))
                    emit(SseFrame(event = "text", data = """{"kind":"text","text":{"delta":"$firstChunk","turnId":"turn-1"}}"""))
                    emit(SseFrame(event = "message", data = """{"kind":"message","message":{"id":"msg_intermediate_1"}}"""))
                    emit(SseFrame(event = "step", data = """{"kind":"step","step":{"phrase":"Searching error codes","state":"started","turnId":"turn-1"}}"""))
                    emit(SseFrame(event = "step", data = """{"kind":"step","step":{"phrase":"Searching error codes","state":"ended","ok":true,"turnId":"turn-1"}}"""))
                    emit(SseFrame(event = "text", data = """{"kind":"text","text":{"delta":"$secondChunk","turnId":"turn-1"}}"""))
                    emit(SseFrame(event = "message", data = """{"kind":"message","message":{"id":"msg_intermediate_2"}}"""))
                    emit(SseFrame(event = "text", data = """{"kind":"text","text":{"delta":"$unsavedSuffix","turnId":"turn-1"}}"""))
                    allowTurnEnd.await()
                    turnCompleted = true
                    emit(SseFrame(event = "turn", data = """{"kind":"turn","turn":{"state":"ended","turnId":"turn-1"}}"""))
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "inv2660",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )
            assertEquals(listOf("msg_prior"), coordinator.refreshConversationMessages("conv_alpha").map { it.id })
            val renderedSnapshots = mutableListOf<Triple<String, String, Boolean>>()
            val streamJob = launch {
                coordinator.collectConversationStream("conv_alpha") { draft ->
                    val timeline = ConversationNoiseReducer.projectTimeline(
                        messages = coordinator.readCachedMessages("conv_alpha"),
                        liveTurn = draft,
                        isHostReachable = true,
                    )
                    val committedText = timeline
                        .filterIsInstance<VirtualizedChatTimelineItem.CommittedTurnItem>()
                        .filter { it.message.kind == "agent" }
                        .joinToString("") { it.message.text }
                    val liveItem = timeline.filterIsInstance<VirtualizedChatTimelineItem.LiveStreamingTurnItem>().singleOrNull()
                    renderedSnapshots.add(
                        Triple(committedText, liveItem?.draft?.responseText.orEmpty(), liveItem?.draft?.isRunning == true),
                    )
                }
            }
            runCurrent()

            val savedText = priorTurnText + firstChunk + secondChunk
            assertTrue(
                renderedSnapshots.any { (committed, live, running) ->
                    committed == priorTurnText && live == firstChunk && running
                },
                renderedSnapshots.toString(),
            )
            assertTrue(
                renderedSnapshots.any { (committed, live, running) ->
                    committed == savedText && live == unsavedSuffix && running
                },
                renderedSnapshots.toString(),
            )
            assertEquals(3, messageReads)
            assertEquals(savedText, coordinator.readCachedMessages("conv_alpha").filter { it.kind == "agent" }.joinToString("") { it.text })
            assertEquals(unsavedSuffix, coordinator.liveTurns.value["conv_alpha"]?.responseText)

            coordinator.refreshConversationMessages("conv_alpha")
            coordinator.refreshConversationMessages("conv_alpha")
            assertEquals(5, messageReads)
            assertEquals(unsavedSuffix, coordinator.liveTurns.value["conv_alpha"]?.responseText)
            assertEquals(
                savedText + unsavedSuffix,
                coordinator.readCachedMessages("conv_alpha").filter { it.kind == "agent" }.joinToString("") { it.text } +
                    coordinator.liveTurns.value["conv_alpha"]?.responseText.orEmpty(),
            )

            allowTurnEnd.complete(Unit)
            streamJob.join()
            assertEquals(6, messageReads)
            assertNull(coordinator.liveTurns.value["conv_alpha"])
            val committedMessages = coordinator.readCachedMessages("conv_alpha")
            assertEquals(listOf("msg_prior", "msg_intermediate_1", "msg_steps_1", "msg_intermediate_2", "msg_final"), committedMessages.map { it.id })
            assertEquals(savedText + unsavedSuffix, committedMessages.filter { it.kind == "agent" }.joinToString("") { it.text })

            coordinator.applyConversationStreamFrame(
                "conv_alpha",
                SseFrame(event = "turn", data = """{"kind":"turn","turn":{"state":"started","turnId":"turn-2"}}"""),
            )
            coordinator.applyConversationStreamFrame(
                "conv_alpha",
                SseFrame(event = "text", data = """{"kind":"text","text":{"delta":"$priorTurnText","turnId":"turn-2"}}"""),
            )
            val nextTurnTimeline = ConversationNoiseReducer.projectTimeline(
                messages = coordinator.readCachedMessages("conv_alpha"),
                liveTurn = coordinator.liveTurns.value["conv_alpha"],
                isHostReachable = true,
            )
            val nextTurnDurableText = nextTurnTimeline
                .filterIsInstance<VirtualizedChatTimelineItem.CommittedTurnItem>()
                .filter { it.message.kind == "agent" }
                .joinToString("") { it.message.text }
            val nextTurnLiveText = nextTurnTimeline
                .filterIsInstance<VirtualizedChatTimelineItem.LiveStreamingTurnItem>()
                .single()
                .draft
                .responseText
            assertEquals(priorTurnText, nextTurnLiveText)
            assertEquals(savedText + unsavedSuffix + priorTurnText, nextTurnDurableText + nextTurnLiveText)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `missing conversation update time stays absent and sorts oldest`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2661-missing-updated-at").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("inv2661", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            fun wireConversation(id: String, updatedAt: OffsetDateTime?) = Conversation(
                id = id,
                agentId = "ag_1",
                agentName = "Builder",
                kind = "main",
                title = id,
                updatedAt = updatedAt,
                running = false,
                canWrite = true,
            )
            val missing = wireConversation("conv_missing", null)
            val epoch = wireConversation("conv_epoch", at(0L))
            val older = wireConversation("conv_older", at(1L))
            val newer = wireConversation("conv_newer", at(2L))
            val transport = ApiTransport { req ->
                if (req.path.startsWith("/api/v1/conversations?")) {
                    ok(
                        ConversationPage.serializer(),
                        ConversationPage(items = listOf(missing, epoch, older, newer)),
                    )
                } else {
                    TransportResponse(404)
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "inv2661",
                store = store,
                transportProvider = { transport },
            )

            val summaries = coordinator.refreshConversations()
            assertEquals(listOf("conv_newer", "conv_older", "conv_epoch", "conv_missing"), summaries.map { it.id })
            assertNull(summaries.single { it.id == "conv_missing" }.updatedAt)
            assertEquals("1970-01-01T00:00:00Z", summaries.single { it.id == "conv_epoch" }.updatedAt)
            assertEquals(at(1L).toInstant().toString(), summaries.single { it.id == "conv_older" }.updatedAt)
            assertEquals(at(2L).toInstant().toString(), summaries.single { it.id == "conv_newer" }.updatedAt)
            assertEquals(summaries, coordinator.readCachedConversations())

            val legacyCacheEntry = LumenBoxJson.default.decodeFromString(
                ConversationSummary.serializer(),
                """{"id":"conv_legacy","title":"Cached","agentId":"ag_1","updatedAt":"2026-04-18T10:00:00Z"}""",
            )
            assertEquals("2026-04-18T10:00:00Z", legacyCacheEntry.updatedAt)
            val cacheEntryWithoutDate = LumenBoxJson.default.decodeFromString(
                ConversationSummary.serializer(),
                """{"id":"conv_missing_cache","title":"Cached","agentId":"ag_1"}""",
            )
            assertNull(cacheEntryWithoutDate.updatedAt)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ---- 2. The change ledger ----

    @Test
    fun `a page of 26 deliverables without work records retries the entire page after interruption`() = runTest {
        val root = Files.createTempDirectory("deliverable-page").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), root)
            store.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://org.example"))
            val records = (1L..26L).map { change(it, "deliverable", "d_$it", workId = "wrk_1") }
            var interrupt = true
            val transport = ApiTransport { req ->
                if (req.path == "/api/v1/changes?since=0") {
                    ok(Changes.serializer(), Changes(items = records, durableSeq = 26, hasMore = false, reset = false))
                } else {
                    assertTrue(req.path.startsWith("/api/v1/deliverables/"))
                    val id = req.path.substringAfterLast('/')
                    if (interrupt && id == "d_26") throw java.io.IOException()
                    ok(Deliverable.serializer(), deliverable(id, "wrk_1", "$id.txt", "link", at(1_764_280_000L)))
                }
            }
            val sync = ConversationAndBoardCoordinator(connectionId = "org", store = store, transportProvider = { transport })
            assertTrue(runCatching { sync.syncDurableChanges() }.exceptionOrNull() is java.io.IOException)
            assertEquals(0L, sync.currentDurableSeq())
            interrupt = false
            assertEquals(26L, sync.syncDurableChanges())
            assertEquals(records.map { it.id }.toSet(), sync.readCachedDeliverables().map { it.id }.toSet())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `an interrupted change cannot advance the stream past the last applied event`() = runTest {
        val root = Files.createTempDirectory("event-interrupted").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), root)
            store.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://org.example"))
            val cursors = mutableListOf<String?>()
            val frame = SseFrame(id = "7", event = "change",
                data = json.encodeToString(ChangeRecord.serializer(), change(7, "deliverable", "d_7", workId = "wrk_1")))
            val events = LiveSseConnector { _, _, last ->
                cursors += last
                kotlinx.coroutines.flow.flow {
                    if (last == null) emit(SseFrame(id = "6", event = "ready", data = ""))
                    if (last != "7") emit(frame)
                }
            }
            var transport: ApiTransport? = ApiTransport { throw java.io.IOException() }
            val sync = ConversationAndBoardCoordinator(connectionId = "org", store = store,
                transportProvider = { transport }, sseConnectorProvider = { events })
            assertTrue(runCatching { sync.collectGlobalEventsStream() }.exceptionOrNull() is java.io.IOException)
            assertEquals(6L, sync.currentDurableSeq())
            transport = null
            assertTrue(runCatching { sync.collectGlobalEventsStream() }.exceptionOrNull() is java.io.IOException)
            transport = ApiTransport { ok(Deliverable.serializer(), deliverable("d_7", "wrk_1", "seven", "link", at(1_764_280_000L))) }
            sync.collectGlobalEventsStream()
            sync.collectGlobalEventsStream()
            assertEquals(listOf(null, "6", "6", "7"), cursors)
            assertEquals(7L, sync.currentDurableSeq())
            assertEquals("d_7", sync.readCachedDeliverables().single().id)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `work completion alone invalidates open detail and refreshes the waiting question`() = runTest {
        val root = Files.createTempDirectory("work-sync").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), root)
            store.addConnection(connection("org-main", InstallationConnection.Kind.ORGANISATION, "https://acme.lumenbox.example"))
            store.openOfflineStore("org-main").advanceDurableSeq(100L)
            var waiting = true
            val transport = ApiTransport { req ->
                when {
                    "cursor=more" in req.path -> ok(InboxPage.serializer(), InboxPage(items = listOf(questionItem(id = "other"))))
                    req.path.startsWith("/api/v1/inbox") -> ok(InboxPage.serializer(), InboxPage(
                        items = if (waiting) listOf(questionItem().copy(workId = "w")) else emptyList(),
                        nextCursor = "more",
                    ))
                    req.path == "/api/v1/work/w" -> ok(Work.serializer(),
                        work("w", "Review", if (waiting) "blocked" else "done", waitsOnMe = waiting))
                    req.path == "/api/v1/changes?since=100" -> ok(Changes.serializer(),
                        Changes(items = listOf(change(101, "work", "w")), durableSeq = 101, hasMore = false, reset = false))
                    else -> error(req.path)
                }
            }
            val sync = ConversationAndBoardCoordinator("org-main", store, { transport })
            assertTrue(sync.getWork("w")!!.waitsOnMe)
            assertEquals(2, sync.refreshInboxSnapshot().size)
            assertEquals(0, sync.remoteWorkRevision.value)
            waiting = false
            sync.syncDurableChanges()
            assertEquals(1, sync.remoteWorkRevision.value)
            assertEquals("other", sync.readCachedInboxItems().single().id)
            assertFalse(sync.readCachedWorkItems().single().waitsOnMe)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `authorized reports and person images survive mapping without internal notice rows`() {
        val ref = com.lumenopen.lumenbox.generated.models.MessageFileReference("/reports/a.md", "a.md", "d1")
        val image = com.lumenopen.lumenbox.generated.models.MessageAttachment("a1", "screen.png", mimeType = "image/png")
        val report = Message("m1", "c", "agent", text = "report", fileReferences = listOf(ref))
        assertEquals(listOf(ref), report.toDomain().fileReferences)
        val upload = report.copy(id = "m2", kind = "person", text = "", attachments = listOf(image)).toDomain()
        assertTrue(upload.fileReferences.isEmpty())
        assertEquals("a1", upload.attachments.single().attachmentId)
        assertEquals("image", upload.attachments.single().kind)
        val notice = Message("m3", "c", "notice")
        val messages = listOf(upload, notice.toDomain(), notice.copy(id = "m4", text = "Public").toDomain())
        assertEquals(2, ConversationNoiseReducer.projectTimeline(messages, null, true).size)
    }

    @Test
    fun `catch-up follows each change record to its content before the watermark moves`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2257-changes").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, File(tmpDir, "store"))
            store.addConnection(connection("org-main", InstallationConnection.Kind.ORGANISATION, "https://acme.lumenbox.example"))
            store.openOfflineStore("org-main").advanceDurableSeq(100L)

            val seenPaths = mutableListOf<String>()
            val transport = ApiTransport { req ->
                seenPaths.add("${req.method} ${req.path}")
                when {
                    req.path == "/api/v1/changes?since=100" -> ok(
                        Changes.serializer(),
                        Changes(
                            items = listOf(
                                change(101, "conversation", "conv_1"),
                                change(102, "message", "m_1", conversationId = "conv_1"),
                                change(103, "inbox", "question:inb_1"),
                            ),
                            durableSeq = 105,
                            hasMore = true,
                            reset = false,
                        ),
                    )
                    req.path == "/api/v1/changes?since=105" -> ok(
                        Changes.serializer(),
                        Changes(
                            items = listOf(
                                change(106, "message", "m_2", conversationId = "conv_1"),
                                change(107, "work", "wrk_1"),
                                change(108, "work", "wrk_2"),
                                change(109, "deliverable", "deliv_1", workId = "wrk_1"),
                                change(110, "agent", "ag_1"),
                            ),
                            durableSeq = 112,
                            hasMore = false,
                            reset = false,
                        ),
                    )
                    req.path.startsWith("/api/v1/conversations?") -> ok(
                        ConversationPage.serializer(),
                        ConversationPage(
                            items = listOf(
                                Conversation(id = "conv_1", agentId = "ag_1", agentName = "Builder", kind = "main", title = "Release 0.5", updatedAt = at(1_764_276_120L), running = false, canWrite = true)
                            )
                        ),
                    )
                    req.path.startsWith("/api/v1/conversations/conv_1/messages") -> ok(
                        MessagePage.serializer(),
                        MessagePage(
                            items = listOf(
                                Message(id = "m_1", conversationId = "conv_1", kind = "person", at = at(1_764_276_001L), text = "Ship release"),
                                agentMessage("m_2", "conv_1", "Staging green", 1_764_276_120L),
                            )
                        ),
                    )
                    req.path.startsWith("/api/v1/inbox") -> ok(
                        InboxPage.serializer(),
                        InboxPage(items = listOf(questionItem(id = "question:inb_1", title = "Target staging first?", options = listOf("Yes", "No")))),
                    )
                    req.path == "/api/v1/work/wrk_1" -> ok(Work.serializer(), work("wrk_1", "Deploy staging", "review", waitsOnMe = true, deliverableIds = listOf("deliv_1")))
                    req.path == "/api/v1/work/wrk_2" -> ok(Work.serializer(), work("wrk_2", "Audit report", "future_custom_stage", waitsOnMe = true))
                    req.path == "/api/v1/deliverables/deliv_1" -> ok(Deliverable.serializer(), deliverable("deliv_1", "wrk_1", "staging-smoke.pdf", "l1", at(1_764_280_000L)))
                    else -> TransportResponse(404, emptyMap(), """{"code":"api-not-found","error":"no such thing","requestId":"r"}""".toByteArray(StandardCharsets.UTF_8))
                }
            }

            val coordinator = ConversationAndBoardCoordinator(connectionId = "org-main", store = store, transportProvider = { transport })
            val inboxCoordinator = NeedsYouInboxCoordinator(connectionId = "org-main", store = store, transportProvider = { transport })

            val finalSeq = coordinator.syncDurableChanges()
            assertEquals(112L, finalSeq)

            // Each record was followed to its content: the work, the deliverable and the inbox were read one by one.
            assertTrue("/api/v1/work/wrk_1" in seenPaths.map { it.removePrefix("GET ") }, seenPaths.toString())
            assertTrue("/api/v1/work/wrk_2" in seenPaths.map { it.removePrefix("GET ") })
            assertTrue("/api/v1/deliverables/deliv_1" in seenPaths.map { it.removePrefix("GET ") })
            assertEquals(2, seenPaths.count { it.startsWith("GET /api/v1/conversations/conv_1/messages") }, "a message's record names the conversation it is in")
            assertEquals(2, seenPaths.count { it.startsWith("GET /api/v1/conversations?") })
            assertFalse(seenPaths.any { "GET /api/v1/agents/" in it }, "agents are read where they are listed")

            val convs = coordinator.readCachedConversations()
            assertEquals(listOf("conv_1"), convs.map { it.id })
            assertFalse(convs.single().running)
            assertTrue(convs.single().canWrite)

            val msgs = coordinator.readCachedMessages("conv_1")
            assertEquals(listOf("m_1", "m_2"), msgs.map { it.id })
            assertEquals("user", msgs.first().role.rawValue)

            // Top-level Needs you count and the encrypted inbox snapshot came from `GET /inbox`.
            assertEquals(1, store.topLevelNeedsYouProjection().single().needsYouCount)
            assertEquals(1, inboxCoordinator.readCachedItems().size)

            val workItems = coordinator.readCachedWorkItems().associateBy { it.id }
            assertEquals(OpenEnum.Known(WorkStateKind.REVIEW, "review"), workItems.getValue("wrk_1").state)
            assertTrue(workItems.getValue("wrk_1").waitsOnMe)
            assertEquals(listOf("deliv_1"), workItems.getValue("wrk_1").deliverableIds)
            assertEquals(OpenEnum.Other("future_custom_stage"), workItems.getValue("wrk_2").state, "a state this client does not know arrives as itself")

            val deliverables = coordinator.readCachedDeliverables()
            assertEquals("staging-smoke.pdf", deliverables.single().title)
            assertEquals("wrk_1", deliverables.single().workId)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a page whose content cannot be read is asked for again, and a reset reloads everything`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2257-changes-fail").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, File(tmpDir, "store"))
            store.addConnection(connection("org-fail", InstallationConnection.Kind.ORGANISATION, "https://acme.lumenbox.example"))
            store.openOfflineStore("org-fail").advanceDurableSeq(100L)

            var workReachable = false
            var reset = false
            val seenPaths = mutableListOf<String>()
            val transport = ApiTransport { req ->
                seenPaths.add("${req.method} ${req.path}")
                when {
                    req.path.startsWith("/api/v1/changes") -> ok(
                        Changes.serializer(),
                        Changes(items = listOf(change(101, "work", "wrk_1")), durableSeq = 101, hasMore = false, reset = reset),
                    )
                    req.path == "/api/v1/work/wrk_1" -> if (workReachable) ok(Work.serializer(), work("wrk_1", "Deploy staging", "doing")) else TransportResponse(503)
                    req.path.startsWith("/api/v1/board") -> ok(
                        Board.serializer(),
                        Board(columns = listOf(BoardColumn(id = "doing", title = "进行中", total = 1, cards = listOf(work("wrk_1", "Deploy staging", "doing"))))),
                    )
                    req.path.startsWith("/api/v1/work?") -> ok(WorkPage.serializer(), WorkPage(items = listOf(work("wrk_1", "Deploy staging", "doing"))))
                    req.path.startsWith("/api/v1/conversations?") -> ok(ConversationPage.serializer(), ConversationPage(items = emptyList()))
                    req.path.startsWith("/api/v1/inbox") -> ok(InboxPage.serializer(), InboxPage(items = emptyList()))
                    else -> TransportResponse(404)
                }
            }
            val coordinator = ConversationAndBoardCoordinator(connectionId = "org-fail", store = store, transportProvider = { transport })

            // The work cannot be read: the page is not dealt with, and the watermark stays where it was.
            assertThrows(java.lang.IllegalStateException::class.java) {
                kotlinx.coroutines.runBlocking { coordinator.syncDurableChanges() }
            }
            assertEquals(100L, coordinator.currentDurableSeq())
            assertTrue(coordinator.readCachedWorkItems().isEmpty())

            workReachable = true
            assertEquals(101L, coordinator.syncDurableChanges())
            assertEquals("GET /api/v1/changes?since=100", seenPaths.filter { it.startsWith("GET /api/v1/changes") }.last(), "the same page is asked for again")
            assertEquals("doing", coordinator.readCachedWorkItems().single().state.rawValue)

            // Too far behind to be told change by change: everything is read again, then the watermark moves.
            reset = true
            seenPaths.clear()
            assertEquals(101L, coordinator.syncDurableChanges())
            assertTrue(seenPaths.any { it.startsWith("GET /api/v1/board") })
            assertTrue(seenPaths.any { it.startsWith("GET /api/v1/work?") })
            assertTrue(seenPaths.any { it.startsWith("GET /api/v1/conversations?") })
            assertTrue(seenPaths.any { it.startsWith("GET /api/v1/inbox") })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a deleted thing is removed, and the new operations reach it`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2257-changes-delete").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, File(tmpDir, "store"))
            store.addConnection(connection("org-del", InstallationConnection.Kind.ORGANISATION, "https://acme.lumenbox.example"))

            var conv2Deleted = false
            val transport = ApiTransport { req ->
                when {
                    req.path.startsWith("/api/v1/conversations?") -> ok(
                        ConversationPage.serializer(),
                        ConversationPage(
                            items = listOfNotNull(
                                Conversation(id = "conv_1", agentId = "ag_1", agentName = "Builder", kind = "main", title = "One", running = false, canWrite = true),
                                if (conv2Deleted) null else Conversation(id = "conv_2", agentId = "ag_1", agentName = "Builder", kind = "chat", title = "Two", running = false, canWrite = false),
                            )
                        ),
                    )
                    req.path.startsWith("/api/v1/conversations/conv_1/messages") -> ok(MessagePage.serializer(), MessagePage(items = listOf(agentMessage("m_1", "conv_1", "Kept", 1))))
                    req.path.startsWith("/api/v1/conversations/conv_2/messages") -> ok(MessagePage.serializer(), MessagePage(items = listOf(agentMessage("m_2", "conv_2", "Gone", 2))))
                    req.path.startsWith("/api/v1/changes") -> {
                        conv2Deleted = true
                        ok(
                            Changes.serializer(),
                            Changes(items = listOf(change(5, "conversation", "conv_2", op = "delete"), change(6, "work", "wrk_gone", op = "delete")), durableSeq = 6, hasMore = false, reset = false),
                        )
                    }
                    req.path.startsWith("/api/v1/work/wrk_1/history") -> ok(
                        WorkChangePage.serializer(),
                        WorkChangePage(
                            items = listOf(
                                WorkChange(at = at(3), byKind = "person", byId = "p_1", byName = "Dee", state = "review", note = "Have a look")
                            )
                        ),
                    )
                    req.path == "/api/v1/work/wrk_1" -> ok(Work.serializer(), work("wrk_1", "Deploy staging", "review", waitsOnMe = true, updatedAt = 9))
                    req.path == "/api/v1/agents/ag_1" -> ok(
                        Agent.serializer(),
                        Agent(
                            id = "ag_1", name = "Builder", title = "release manager", boxId = "box_1", boxName = "Home", teams = listOf("eng"), status = "working", isHome = false, hasDesktop = true
                        ),
                    )
                    req.path == "/api/v1/deliverables/deliv_1/content?link=l1" -> TransportResponse(200, emptyMap(), byteArrayOf(1, 2, 3))
                    else -> TransportResponse(404)
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-del",
                store = store,
                transportProvider = { transport },
                serverOriginProvider = { "https://acme.lumenbox.example/" },
            )

            coordinator.refreshConversations()
            coordinator.refreshConversationMessages("conv_1")
            coordinator.refreshConversationMessages("conv_2")
            store.openOfflineStore("org-del").putJson(
                "workSnapshot", "items",
                kotlinx.serialization.builtins.ListSerializer(com.lumenopen.lumenbox.conversation.WorkItemSummary.serializer()),
                listOf(work("wrk_gone", "Gone", "doing").toDomain()),
            )
            assertEquals(2, coordinator.readCachedConversations().size)

            assertEquals(6L, coordinator.syncDurableChanges())

            assertEquals(listOf("conv_1"), coordinator.readCachedConversations().map { it.id })
            assertTrue(coordinator.readCachedMessages("conv_2").isEmpty(), "a conversation's messages go with it")
            assertEquals(listOf("m_1"), coordinator.readCachedMessages("conv_1").map { it.id })
            assertTrue(coordinator.readCachedWorkItems().isEmpty())

            // The operations the draft contract did not have.
            assertEquals("review", coordinator.getWork("wrk_1")?.state?.rawValue)
            assertEquals("release manager", coordinator.getAgent("ag_1")?.title, "an agent's title is not its role")
            val history = coordinator.getWorkHistory("wrk_1")
            assertEquals("Have a look", history.single().note)
            assertEquals("Dee", history.single().byName)

            // The link is a path on the server: the bytes are fetched as that path, through the installation.
            val ticket = com.lumenopen.lumenbox.conversation.DeliverablePreviewTicket(
                id = "deliv_1",
                title = "staging-smoke.pdf",
                mimeType = "application/pdf",
                url = "https://acme.lumenbox.example/api/v1/deliverables/deliv_1/content?link=l1",
                expiresAt = "2026-11-28T21:00:00Z",
            )
            assertTrue(coordinator.downloadDeliverable(ticket).contentEquals(byteArrayOf(1, 2, 3)))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ---- 3. Uploads and the prompt queue ----

    @Test
    fun `idempotent multimedia uploads and clientMessageId prompt queue survive mid-flight drops without re-uploading completed attachments or duplicating turns`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2257-uploads").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, File(tmpDir, "store"))
            store.addConnection(connection("org-upload", InstallationConnection.Kind.ORGANISATION, "https://up.lumenbox.example"))

            val uploadCalls = mutableListOf<TransportRequest>()
            val sendMessageCalls = mutableListOf<TransportRequest>()
            var attemptPhase = 1
            // Phase 1: upload #1 (image) succeeds, upload #2 (voice) fails with 503
            // Phase 2: upload #1 is NOT re-sent; upload #2 succeeds, message POST fails with network exception
            // Phase 3: message POST retries with exact same Idempotency-Key + clientMessageId and succeeds!

            val transport = ApiTransport { req ->
                when {
                    req.method == "POST" && req.path.startsWith("/api/v1/uploads?") -> {
                        uploadCalls.add(req)
                        if (req.path.contains("name=screen.png")) {
                            ok(
                                Upload.serializer(),
                                Upload(id = "att_srv_img_1", conversationId = "conv_media", name = "screen.png", mimeType = "image/png", kind = "image", sizeBytes = 4, expiresAt = at(1_764_280_000L)),
                            )
                        } else if (attemptPhase == 1) {
                            TransportResponse(
                                statusCode = 503,
                                body = """{"code":"box-not-running","error":"The agent's sandbox is not running."}""".toByteArray(),
                            )
                        } else {
                            ok(
                                Upload.serializer(),
                                Upload(id = "att_srv_voice_2", conversationId = "conv_media", name = "note.m4a", mimeType = "audio/mp4", kind = "voice", sizeBytes = 5, expiresAt = at(1_764_280_000L)),
                            )
                        }
                    }

                    req.method == "POST" && req.path == "/api/v1/conversations/conv_media/messages" -> {
                        sendMessageCalls.add(req)
                        if (attemptPhase == 2) {
                            throw java.io.IOException("Subway tunnel handover dropped response")
                        }
                        val decoded = json.decodeFromString(SendMessage.serializer(), String(req.body!!, StandardCharsets.UTF_8))
                        ok(
                            MessageSent.serializer(),
                            MessageSent(messageId = "srv_msg_99", clientMessageId = decoded.clientMessageId, conversationId = "conv_media", acceptedAt = at(1_764_279_660L)),
                        )
                    }

                    else -> TransportResponse(404)
                }
            }

            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-upload",
                store = store,
                transportProvider = { transport },
                clock = { Instant.parse("2026-11-27T21:10:00Z") },
            )

            val imageAtt = LocalUploadAttachment(
                localId = "loc_img",
                fileName = "screen.png",
                mimeType = "image/png",
                kind = AttachmentMediaKind.IMAGE,
                bytes = byteArrayOf(1, 2, 3, 4),
            )
            val voiceAtt = LocalUploadAttachment(
                localId = "loc_voice",
                fileName = "note.m4a",
                mimeType = "audio/mp4",
                kind = AttachmentMediaKind.VOICE,
                bytes = byteArrayOf(5, 6, 7, 8, 9),
            )

            // Phase 1: initial send fails on second upload; optimistic message is visible with pendingSend=true
            val firstMsg = coordinator.sendMessageWithAttachments(
                conversationId = "conv_media",
                text = "Please inspect screenshot and voice note",
                attachments = listOf(imageAtt, voiceAtt),
                explicitClientMessageId = "cmsg_fixed_1",
            )
            assertTrue(firstMsg.pendingSend)
            assertEquals("person", firstMsg.kind)
            assertEquals(PendingMessageDelivery.Failed(PendingUploadProblem.SANDBOX_NOT_RUNNING), firstMsg.pendingDelivery)
            assertEquals(1, coordinator.pendingPromptCount())
            assertFalse(coordinator.hasAutomaticallyRetriablePrompts())
            assertEquals(2, uploadCalls.size) // image (200) + voice (503)
            assertEquals(0, sendMessageCalls.size)
            val voiceFirstIdemKey = uploadCalls[1].idempotencyKey

            // `POST /uploads?conversationId=…&name=…`: the body is the bytes and `Content-Type` the type.
            assertEquals("/api/v1/uploads?conversationId=conv_media&name=screen.png", uploadCalls[0].path)
            assertEquals("image/png", uploadCalls[0].headers["Content-Type"])
            assertTrue(uploadCalls[0].body!!.contentEquals(byteArrayOf(1, 2, 3, 4)))

            // Phase 2: automatic sync leaves the draft alone; explicit retry after sandbox startup
            // uploads only the remaining voice attachment, then the message POST drops.
            attemptPhase = 2
            val reopened = ConversationAndBoardCoordinator("org-upload", store, transportProvider = { transport })
            assertEquals(firstMsg.pendingDelivery, reopened.readCachedMessages("conv_media").single().pendingDelivery)
            assertEquals(0, reopened.flushPendingConversationsQueue())
            assertEquals(2, uploadCalls.size)
            val deliveredInPhase2 = coordinator.retryUndeliveredMessage("conv_media", "cmsg_fixed_1")
            assertEquals(0, deliveredInPhase2)
            assertEquals(PendingMessageDelivery.Unconfirmed, coordinator.readCachedMessages("conv_media").single().pendingDelivery)
            assertTrue(coordinator.hasAutomaticallyRetriablePrompts())
            assertEquals(3, uploadCalls.size) // only voice retried!
            assertEquals("/api/v1/uploads?conversationId=conv_media&name=note.m4a", uploadCalls[2].path)
            assertEquals(voiceFirstIdemKey, uploadCalls[2].idempotencyKey)
            assertEquals(1, sendMessageCalls.size)
            val msgFirstIdemKey = sendMessageCalls[0].idempotencyKey

            // Phase 3: WorkManager / foreground resume flushes again; zero uploads sent, message POST uses exact same Idempotency-Key & clientMessageId!
            attemptPhase = 3
            val deliveredInPhase3 = coordinator.flushPendingConversationsQueue()
            assertEquals(1, deliveredInPhase3)
            assertEquals(0, coordinator.pendingPromptCount())
            assertEquals(3, uploadCalls.size) // still 3!
            assertEquals(2, sendMessageCalls.size)
            assertEquals(msgFirstIdemKey, sendMessageCalls[1].idempotencyKey)

            val sentPayload = json.decodeFromString(SendMessage.serializer(), String(sendMessageCalls[1].body!!, StandardCharsets.UTF_8))
            assertEquals("cmsg_fixed_1", sentPayload.clientMessageId)
            assertEquals(listOf("att_srv_img_1", "att_srv_voice_2"), sentPayload.attachmentIds)
            assertEquals(setOf("clientMessageId", "text", "attachmentIds"), json.parseToJsonElement(String(sendMessageCalls[1].body!!, StandardCharsets.UTF_8)).jsonObject.keys)

            // Timeline deduplicated optimistic pending message into the committed server message
            val timeline = coordinator.readCachedMessages("conv_media")
            assertEquals(1, timeline.size)
            assertFalse(timeline.single().pendingSend)
            assertNull(timeline.single().pendingDelivery)
            assertEquals("srv_msg_99", timeline.single().id)
            assertEquals(0L, coordinator.currentDurableSeq(), "the answer names the message, not a position in the ledger")
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a reopened partial draft re-uploads expired files from the original bytes and delivers only once`() = runTest {
        verifyAttachmentExpiry(expireAfterSubmission = false, legacyMissingFile = false)
    }

    @Test
    fun `discard during an expired attachment post wins over automatic re-upload`() = runTest {
        verifyAttachmentExpiry(expireAfterSubmission = false, legacyMissingFile = false, discardDuringPost = true)
    }

    @Test
    fun `an expired attachment never makes a possibly accepted draft post with new ids`() = runTest {
        verifyAttachmentExpiry(expireAfterSubmission = true, legacyMissingFile = false)
    }

    @Test
    fun `editing a refused upload preserves its bytes across restart until replacement is staged`() = runTest {
        val directory = Files.createTempDirectory("refused-upload").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, directory)
            store.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            val bytes = byteArrayOf(23, 42)
            val file = LocalUploadAttachment("file", "draft.txt", "text/plain", AttachmentMediaKind.FILE, bytes)
            val transport = ApiTransport { request ->
                if (request.path.startsWith("/api/v1/uploads?")) {
                    ok(Upload.serializer(), Upload("upload", "conv", file.fileName, file.mimeType, "file", 2, at(2)))
                } else {
                    TransportResponse(409, body = """{"code":"read-only","error":"Read-only chat"}""".toByteArray())
                }
            }
            val chat = ConversationAndBoardCoordinator("org", store, { transport })
            chat.sendMessageWithAttachments("conv", "Original", listOf(file), "original")
            assertTrue(bytes.contentEquals(chat.refusedAttachments("conv", "original")!!.single().bytes))
            val reopened = InstallationStore(vault, directory)
            val offline = ConversationAndBoardCoordinator("org", reopened, { null })
            val files = checkNotNull(offline.refusedAttachments("conv", "original"))
            offline.sendMessageWithAttachments("conv", "Changed", files, "replacement", replacingRefusal = "original")
            assertEquals("replacement", offline.readCachedMessages("conv").single().clientMessageId)
            val blobs = reopened.openOfflineStore("org")
            assertEquals(null, blobs.get("stagedUploadBlobs", "original_file"))
            assertTrue(bytes.contentEquals(blobs.get("stagedUploadBlobs", "replacement_file")!!))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `model configuration retries the same attachment draft and a lost retry receipt reuses its new identity`() = runTest {
        val directory = Files.createTempDirectory("lumenbox-model-retry").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, directory)
            store.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            val bytes = byteArrayOf(23, 42)
            val file = LocalUploadAttachment("file", "draft.txt", "text/plain", AttachmentMediaKind.FILE, bytes)
            val postRequests = mutableListOf<Pair<String, SendMessage>>()
            val repliesByHeader = mutableMapOf<String, TransportResponse>()
            val repliesById = mutableMapOf<String, TransportResponse>()
            val refused = TransportResponse(409, body = """{"code":"model-not-configured","error":"Set up a model."}""".toByteArray())
            var configured = false
            var uploads = 0
            var accepted = 0
            val transport = ApiTransport { request ->
                if (request.method == "GET") return@ApiTransport ok(MessagePage.serializer(), MessagePage(emptyList()))
                if (request.path.startsWith("/api/v1/uploads?")) {
                    uploads++
                    assertTrue(bytes.contentEquals(request.body!!))
                    ok(Upload.serializer(), Upload("upload", "conv", file.fileName, file.mimeType, "file", 2, at(2)))
                } else {
                    val message = json.decodeFromString(SendMessage.serializer(), request.body!!.toString(StandardCharsets.UTF_8))
                    assertEquals(listOf("upload"), message.attachmentIds)
                    val header = checkNotNull(request.idempotencyKey)
                    postRequests += header to message
                    repliesByHeader[header] ?: repliesById[message.clientMessageId] ?: if (configured) {
                        accepted++
                        val reply = ok(MessageSent.serializer(), MessageSent("message", message.clientMessageId, "conv", at(1)))
                        repliesByHeader[header] = reply
                        repliesById[message.clientMessageId] = reply
                        throw IOException("Accepted, but the response was lost")
                    } else {
                        repliesByHeader[header] = refused
                        repliesById[message.clientMessageId] = refused
                        refused
                    }
                }
            }
            val coordinator = ConversationAndBoardCoordinator("org", store, { transport })
            val pending = coordinator.sendMessageWithAttachments("conv", "Read this file", listOf(file), "draft")
            assertTrue(pending.pendingSend)
            assertEquals(PendingMessageDelivery.Failed(PendingUploadProblem.MODEL_NOT_CONFIGURED), pending.pendingDelivery)
            assertEquals(0, accepted)
            assertEquals(0, coordinator.flushPendingConversationsQueue())
            assertEquals(1, postRequests.size)
            val reopened = InstallationStore(vault, directory)
            val offline = reopened.openOfflineStore("org")
            val retry = ConversationAndBoardCoordinator("org", reopened, { transport })
            assertEquals(pending, retry.readCachedMessages("conv").single())
            assertEquals(null, retry.refusedAttachments("other", "draft"))
            assertTrue(bytes.contentEquals(retry.refusedAttachments("conv", "draft")!!.single().bytes))
            assertTrue(bytes.contentEquals(offline.get("stagedUploadBlobs", "draft_file")!!))
            configured = true
            assertEquals(0, retry.retryUndeliveredMessage("conv", "draft"))
            assertEquals(1, accepted)
            assertEquals(PendingMessageDelivery.Unconfirmed, retry.readCachedMessages("conv").single().pendingDelivery)
            assertEquals(1, retry.retryUndeliveredMessage("conv", "draft"))
            assertEquals(1, accepted)
            assertEquals(1, uploads)
            assertNotEquals(postRequests[0].first, postRequests[1].first)
            assertNotEquals(postRequests[0].second.clientMessageId, postRequests[1].second.clientMessageId)
            assertEquals(postRequests[1], postRequests[2])
            val delivered = retry.readCachedMessages("conv").single()
            assertFalse(delivered.pendingSend)
            assertEquals("draft", delivered.clientMessageId)
            assertEquals("upload", delivered.attachments.single().id)
            assertTrue(offline.rowKeys("stagedUploadBlobs").isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `a model refusal after an ambiguous post cannot replace the original sending identity`() = runTest {
        val directory = Files.createTempDirectory("lumenbox-model-unconfirmed").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), directory)
            store.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            val postRequests = mutableListOf<Pair<String?, SendMessage>>()
            val transport = ApiTransport { request ->
                if (request.method == "GET") return@ApiTransport ok(MessagePage.serializer(), MessagePage(emptyList()))
                val message = json.decodeFromString(SendMessage.serializer(), request.body!!.toString(StandardCharsets.UTF_8))
                postRequests += request.idempotencyKey to message
                if (postRequests.size == 1) throw IOException("Receipt lost")
                TransportResponse(409, body = """{"code":"model-not-configured","error":"Set up a model."}""".toByteArray())
            }
            val coordinator = ConversationAndBoardCoordinator("org", store, { transport })
            assertTrue(coordinator.sendMessageWithAttachments("conv", "Hello", explicitClientMessageId = "draft").pendingSend)
            assertEquals(0, coordinator.retryUndeliveredMessage("conv", "draft"))
            assertEquals(0, coordinator.retryUndeliveredMessage("conv", "draft"))
            assertEquals(2, postRequests.size)
            assertEquals(postRequests[0], postRequests[1])
            assertEquals(PendingMessageDelivery.Unconfirmed, coordinator.readCachedMessages("conv").single().pendingDelivery)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `a legacy partial draft that already lost its source asks the user to attach the original`() = runTest {
        verifyAttachmentExpiry(expireAfterSubmission = false, legacyMissingFile = true)
    }

    private suspend fun TestScope.verifyAttachmentExpiry(
        expireAfterSubmission: Boolean,
        legacyMissingFile: Boolean,
        discardDuringPost: Boolean = false,
    ) {
        val directory = Files.createTempDirectory("lumenbox-attachment-expiry").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, directory)
            store.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            val files = listOf("a", "b").mapIndexed { index, id ->
                LocalUploadAttachment(id, "$id.txt", "text/plain", AttachmentMediaKind.FILE, byteArrayOf(index.toByte(), 42))
            }
            val uploadRequests = mutableListOf<TransportRequest>()
            val uploadsByKey = mutableMapOf<String, Upload>()
            val messageRequests = mutableListOf<Pair<String, SendMessage>>()
            val expiredPostStarted = CompletableDeferred<Unit>()
            val allowExpiredPostToReturn = CompletableDeferred<Unit>()
            val repliesByKey = mutableMapOf<String, TransportResponse>()
            var deliveries = 0
            var now = Instant.parse("2026-12-08T20:00:00Z")
            var partial = !expireAfterSubmission
            val uploadUnknown = TransportResponse(400, body = """{"code":"upload-unknown","error":"Upload unknown"}""".toByteArray())
            val transport = ApiTransport { request ->
                if (request.method == "GET") return@ApiTransport ok(MessagePage.serializer(), MessagePage(emptyList()))
                val requestKey = checkNotNull(request.idempotencyKey)
                if (request.path.startsWith("/api/v1/uploads?")) {
                    uploadRequests += request
                    if (partial && request.path.endsWith("name=b.txt")) throw IOException("Second upload interrupted")
                    val file = files.single { request.path.endsWith("name=${it.fileName}") }
                    assertTrue(file.bytes.contentEquals(request.body!!), "retry must use the original staged bytes")
                    ok(Upload.serializer(), uploadsByKey.getOrPut(requestKey) {
                        val expires = now.plusSeconds(86_400)
                        Upload("upload-${uploadsByKey.size + 1}", "c1", file.fileName, file.mimeType, "file",
                            file.bytes.size.toLong(), at(expires.epochSecond))
                    })
                } else {
                    assertEquals("/api/v1/conversations/c1/messages", request.path)
                    val message = json.decodeFromString(SendMessage.serializer(), request.body!!.toString(StandardCharsets.UTF_8))
                    messageRequests += requestKey to message
                    repliesByKey[requestKey] ?: if (message.attachmentIds!!.any { id ->
                            uploadsByKey.values.none { it.id == id && it.expiresAt.toInstant() > now }
                        }) {
                        repliesByKey[requestKey] = uploadUnknown
                        expiredPostStarted.complete(Unit)
                        allowExpiredPostToReturn.await()
                        uploadUnknown
                    } else {
                        deliveries += 1
                        repliesByKey[requestKey] =
                            ok(MessageSent.serializer(), MessageSent("message", "draft", "c1", at(now.epochSecond)))
                        throw IOException("Accepted, but the response was lost")
                    }
                }
            }
            fun coordinator(installation: InstallationStore) =
                ConversationAndBoardCoordinator("org", installation, transportProvider = { transport }, clock = { now })
            assertTrue(coordinator(store).sendMessageWithAttachments("c1", "Read both files", files, "draft").pendingSend)
            val offline = store.openOfflineStore("org")
            assertEquals(listOf("draft_a", "draft_b"), offline.rowKeys("stagedUploadBlobs").sorted())
            if (legacyMissingFile) {
                val oldBundle = json.parseToJsonElement(offline.getText("stagedPromptBundles", "draft")!!).jsonObject
                offline.putText("stagedPromptBundles", "draft", JsonObject(oldBundle - "messagePostAttempted").toString())
                offline.deleteRow("stagedUploadBlobs", "draft_a")
            }
            now = now.plusSeconds(86_401)
            partial = false
            if (expireAfterSubmission) repliesByKey.clear() // Outside the server's message replay window too.
            val reopenedStore = InstallationStore(vault, directory)
            val reopened = coordinator(reopenedStore)
            val foreground = async { reopened.flushPendingConversationsQueue() }
            if (expireAfterSubmission) {
                assertEquals(0, foreground.await())
                assertEquals(1, messageRequests.size)
                assertFalse(reopened.hasAutomaticallyRetriablePrompts())
                assertEquals(PendingMessageDelivery.Unconfirmed, reopened.readCachedMessages("c1").single().pendingDelivery)
                assertEquals(0, reopened.retryUndeliveredMessage("c1", "draft"))
                assertEquals(1, deliveries)
                return
            }
            expiredPostStarted.await()
            if (discardDuringPost) {
                val discard = launch(start = CoroutineStart.UNDISPATCHED) {
                    reopened.deleteUndeliveredMessage("c1", "draft")
                }
                discard.cancelAndJoin()
                allowExpiredPostToReturn.complete(Unit)
                assertEquals(0, foreground.await())
                assertEquals(1, messageRequests.size, "a refused submission must not retry after Delete")
                assertEquals(0, deliveries)
                assertEquals(3, uploadRequests.size, "the source files must not be re-uploaded")
                assertTrue(reopened.readCachedMessages("c1").isEmpty())
                assertEquals(0, reopened.pendingPromptCount())
                assertTrue(reopenedStore.openOfflineStore("org").rowKeys("stagedUploadBlobs").isEmpty())
                return
            }
            val requestsBeforeWorker = messageRequests.size
            val worker = async(start = CoroutineStart.UNDISPATCHED) {
                coordinator(reopenedStore).flushPendingConversationsQueue()
            }
            val requestsWithReplyPending = messageRequests.size
            allowExpiredPostToReturn.complete(Unit)
            assertEquals(requestsBeforeWorker, requestsWithReplyPending, "a second coordinator must not resend an in-flight draft")
            assertEquals(0, foreground.await())
            assertEquals(if (legacyMissingFile) 0 else 1, worker.await())

            if (legacyMissingFile) {
                val expected = PendingMessageDelivery.Failed(PendingUploadProblem.SOURCE_MISSING)
                assertEquals(expected, reopened.readCachedMessages("c1").single().pendingDelivery)
                val calls = uploadRequests.size
                assertFalse(reopened.hasAutomaticallyRetriablePrompts())
                assertEquals(0, reopened.retryUndeliveredMessage("c1", "draft"))
                assertEquals(calls, uploadRequests.size)
                assertEquals(0, deliveries)
                return
            }

            assertEquals(1, deliveries)
            assertEquals(5, uploadRequests.size, "the server did not identify which upload id was invalid")
            val firstUploadKey = uploadRequests.first().idempotencyKey
            assertTrue(uploadRequests[3].idempotencyKey != firstUploadKey)
            val firstPost = messageRequests[0]
            val replacementPost = messageRequests[1]
            assertEquals(listOf("upload-1", "upload-2"), firstPost.second.attachmentIds)
            assertEquals(listOf("upload-3", "upload-4"), replacementPost.second.attachmentIds)
            assertTrue(firstPost.first != replacementPost.first, "the host caches the refusal under the original POST key")
            assertEquals("draft", replacementPost.second.clientMessageId)
            assertEquals(replacementPost, messageRequests[2], "a lost acknowledgement must replay the exact admitted request")
            assertEquals(1, deliveries)
            assertFalse(reopened.readCachedMessages("c1").single().pendingSend)
            assertTrue(reopenedStore.openOfflineStore("org").rowKeys("stagedUploadBlobs").isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `only authenticated retries of a consented send share its original short lived trace`() = runTest {
        val directory = Files.createTempDirectory("send-trace").toFile()
        try {
            var time = 1700000000000L
            val vault = InMemoryKeyStoreVault()
            fun store() = InstallationStore(vault, directory, SendTracing(false, { "first" }) { time })
            val original = store()
            original.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            val offline = ConversationAndBoardCoordinator("org", original, { null })
            offline.sendMessageWithAttachments("conv", "Hello", explicitClientMessageId = "draft")
            time += 1000
            val reopened = store()
            val tokens = OrganisationTokenManager(reopened, vault, File(directory, "locks"),
                refreshRoundTrip = { _, _ -> error("Unexpected refresh") })
            tokens.seedAuthenticatedSession("org", "access", refreshToken = "refresh")
            val posts = mutableListOf<TransportRequest>()
            val header = "X-LumenBox-Send-Trace"
            val wire = mutableListOf<Map<String, String>>()
            val transport = tokens.createAuthenticatedTransport("org") { _, request, headers ->
                if (request.method == "POST") {
                    posts += request
                    wire += headers
                } else {
                    assertNull(headers[header])
                }
                throw IOException("No receipt")
            }
            val online = ConversationAndBoardCoordinator("org", reopened, { transport })
            online.flushPendingConversationsQueue()
            val first = posts.single()
            val trace = requireNotNull(wire.single()[header])
            assertEquals("Bearer access", wire.single()["Authorization"])
            assertEquals(first.idempotencyKey, wire.single()["Idempotency-Key"])
            assertTrue(trace.matches(Regex("v1:android:[a-f0-9]{32}:1700000000000")))
            assertNull(first.headers[header])
            assertFalse(first.body!!.decodeToString().contains(trace.split(':')[2]))
            time += 898999
            online.flushPendingConversationsQueue()
            assertEquals(2, posts.size)
            assertEquals(first.idempotencyKey, posts.last().idempotencyKey)
            assertEquals(trace, wire.last()[header])
            time++
            online.flushPendingConversationsQueue()
            assertEquals(3, posts.size)
            assertNull(wire.last()[header])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `new sends get independent traces and new consent cannot backfill old drafts`() {
        var consent: String? = null
        val tracing = SendTracing(false, { consent })
        val disabled = tracing.begin()
        consent = "one"
        assertNull(tracing.header(disabled))
        val first = requireNotNull(tracing.header(tracing.begin()))
        val second = requireNotNull(tracing.header(tracing.begin()))
        assertNotEquals(first()!!.split(':')[2], second()!!.split(':')[2])
        consent = null
        assertNull(first())
        consent = "two"
        assertNull(second())
        assertNull(SendTracing(false, { error("unavailable") }).begin())
    }

    @Test
    fun `an offline message remains queued after reopening until a post makes delivery uncertain`() = runTest {
        val directory = Files.createTempDirectory("lumenbox-pending-status").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, directory)
            store.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            val offline = ConversationAndBoardCoordinator("org", store, { null })
            val queued = offline.sendMessageWithAttachments("conv", "Hello", explicitClientMessageId = "draft")
            assertEquals(PendingMessageDelivery.Queued, queued.pendingDelivery)

            val reopened = InstallationStore(vault, directory)
            val transport = ApiTransport { throw IOException("No receipt") }
            val online = ConversationAndBoardCoordinator("org", reopened, { transport })
            assertEquals(PendingMessageDelivery.Queued, online.readCachedMessages("conv").single().pendingDelivery)
            assertEquals(0, online.flushPendingConversationsQueue())
            assertEquals(PendingMessageDelivery.Unconfirmed, online.readCachedMessages("conv").single().pendingDelivery)
            assertTrue(online.hasAutomaticallyRetriablePrompts())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `a stopped sandbox holds later prompts in its conversation until the queued file is sent`() = runTest {
        val directory = Files.createTempDirectory("lumenbox-blocked-attachment").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), directory)
            store.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            val delivered = mutableListOf<String>()
            var sandboxRunning = false
            var time = Instant.parse("2026-12-08T20:00:00Z")
            val transport = ApiTransport { req ->
                if (req.path.startsWith("/api/v1/uploads?")) {
                    if (!sandboxRunning) TransportResponse(
                        503, body = """{"code":"box-not-running","error":"Sandbox is stopped."}""".toByteArray(),
                    )
                    else ok(Upload.serializer(), Upload(
                        id = "att", conversationId = "blocked", name = "note.txt", mimeType = "text/plain",
                        kind = "file", sizeBytes = 1, expiresAt = at(time.plusSeconds(60).epochSecond),
                    ))
                } else {
                    val prompt = json.decodeFromString(SendMessage.serializer(), req.body!!.decodeToString())
                    delivered.add(prompt.clientMessageId)
                    val conversation = req.path.substringBeforeLast('/').substringAfterLast('/')
                    ok(MessageSent.serializer(), MessageSent("sent-${prompt.clientMessageId}", prompt.clientMessageId,
                        conversation, at(time.epochSecond)))
                }
            }
            val coordinator = ConversationAndBoardCoordinator("org", store, { transport }, clock = { time })
            coordinator.sendMessageWithAttachments(
                "blocked", "Read the file",
                listOf(LocalUploadAttachment("local", "note.txt", "text/plain", AttachmentMediaKind.FILE, byteArrayOf(1))),
                explicitClientMessageId = "attachment",
            )
            time = time.plusMillis(250)
            coordinator.sendMessageWithAttachments("blocked", "What is the answer?", explicitClientMessageId = "follow-up")
            assertFalse(coordinator.hasAutomaticallyRetriablePrompts())
            assertEquals(0, coordinator.retryUndeliveredMessage("blocked", "follow-up"))
            assertTrue(delivered.isEmpty())

            time = time.plusSeconds(1)
            coordinator.sendMessageWithAttachments("other", "Unrelated", explicitClientMessageId = "unrelated")
            assertEquals(listOf("unrelated"), delivered)

            sandboxRunning = true
            assertEquals(1, coordinator.retryUndeliveredMessage("blocked", "attachment"))
            assertTrue(coordinator.hasAutomaticallyRetriablePrompts())
            assertEquals(1, coordinator.flushPendingConversationsQueue())
            assertEquals(listOf("unrelated", "attachment", "follow-up"), delivered)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `deleting a prompt during background upload prevents its send and does not restore it`() = runTest {
        val directory = Files.createTempDirectory("lumenbox-delete-draft").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), directory)
            store.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            val foreground = ConversationAndBoardCoordinator("org", store, { null })
            foreground.sendMessageWithAttachments(
                conversationId = "conv",
                text = "Discard me",
                attachments = listOf(LocalUploadAttachment("local", "image.png", "image/png", AttachmentMediaKind.IMAGE, byteArrayOf(1))),
                explicitClientMessageId = "draft",
            )
            val requests = mutableListOf<String>()
            val background = ConversationAndBoardCoordinator("org", store, {
                ApiTransport { request ->
                    requests += request.path
                    foreground.deleteUndeliveredMessage("conv", "draft")
                    ok(Upload.serializer(), Upload(id = "remote", conversationId = "conv", name = "image.png",
                        mimeType = "image/png", kind = "image", sizeBytes = 1, expiresAt = at(100)))
                }
            })

            assertEquals(0, background.flushPendingConversationsQueue())
            assertTrue(requests.single().startsWith("/api/v1/uploads?"))
            assertEquals(0, foreground.pendingPromptCount())
            assertTrue(foreground.readCachedMessages("conv").isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `discard survives navigation while another draft is posting`() = runTest {
        val directory = Files.createTempDirectory("lumenbox-delete-during-post").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), directory)
            store.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            var now = Instant.parse("2026-01-01T00:00:00Z")
            val foreground = ConversationAndBoardCoordinator("org", store, { null }, clock = { now })
            foreground.sendMessageWithAttachments("conv", "Send me", explicitClientMessageId = "draft")
            now = now.plusSeconds(1)
            foreground.sendMessageWithAttachments(
                "conv", "Discard me",
                attachments = listOf(LocalUploadAttachment("local", "image.png", "image/png", AttachmentMediaKind.IMAGE, byteArrayOf(1))),
                explicitClientMessageId = "discard",
            )
            val postStarted = CompletableDeferred<Unit>()
            val allowPostToReturn = CompletableDeferred<Unit>()
            val requests = mutableListOf<String>()
            val background = ConversationAndBoardCoordinator("org", store, {
                ApiTransport { request ->
                    requests += request.path
                    if (requests.size == 1) {
                        postStarted.complete(Unit)
                        allowPostToReturn.await()
                        ok(MessageSent.serializer(), MessageSent("message", "draft", "conv", at(1)))
                    } else {
                        TransportResponse(503)
                    }
                }
            })
            val send = async { background.flushPendingConversationsQueue() }
            postStarted.await()
            val discard = launch(start = CoroutineStart.UNDISPATCHED) {
                foreground.deleteUndeliveredMessage("conv", "discard")
            }
            discard.cancelAndJoin()
            assertEquals(listOf("draft"), foreground.readCachedMessages("conv").map { it.clientMessageId })
            val delete = async(start = CoroutineStart.UNDISPATCHED) {
                foreground.deleteUndeliveredMessage("conv", "draft")
            }
            val removalCompletedInFlight = delete.isCompleted
            allowPostToReturn.complete(Unit)
            assertFalse(removalCompletedInFlight, "deletion cannot cancel a message after submission starts")
            assertEquals(1, send.await())
            delete.await()
            assertEquals(listOf("/api/v1/conversations/conv/messages"), requests)
            assertEquals("message", foreground.readCachedMessages("conv").single().id)
            assertEquals(0, foreground.pendingPromptCount())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `retrying a message skips other drafts and cannot send it from another conversation`() = runTest {
        val directory = Files.createTempDirectory("lumenbox-retry-one").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), directory)
            store.addConnection(connection("org", InstallationConnection.Kind.ORGANISATION, "https://example.org"))
            val sent = mutableListOf<String>()
            var online = false
            val coordinator = ConversationAndBoardCoordinator("org", store, {
                if (!online) null else ApiTransport { request ->
                    val message = json.decodeFromString(SendMessage.serializer(), String(request.body!!, StandardCharsets.UTF_8))
                    sent += message.clientMessageId
                    if (message.clientMessageId == "b") ok(MessageSent.serializer(), MessageSent("sent", "b", "conv", at(1)))
                    else TransportResponse(503)
                }
            })
            for (id in listOf("a", "b")) {
                coordinator.sendMessageWithAttachments("conv", id, emptyList(), explicitClientMessageId = id)
            }
            online = true

            assertEquals(0, coordinator.retryUndeliveredMessage("other", "b"))
            assertEquals(1, coordinator.retryUndeliveredMessage("conv", "b"))
            assertEquals(listOf("b"), sent)
            assertEquals("a", coordinator.readCachedMessages("conv").single { it.pendingSend }.clientMessageId)

            assertEquals(0, coordinator.flushPendingConversationsQueue())
            assertEquals(listOf("b", "a"), sent)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `only a matching receipt or transcript clears an ambiguous post across restart and installations`() = runTest {
        val directory = Files.createTempDirectory("lumenbox-receipts").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, directory)
            for (id in listOf("org", "other")) {
                store.addConnection(connection(id, InstallationConnection.Kind.ORGANISATION, "https://$id.example.org"))
            }
            val unauthenticated = ApiTransport { throw OrganisationAuthException(AuthProblem.MISSING_REFRESH_TOKEN) }
            val queued = ConversationAndBoardCoordinator("org", store, { unauthenticated })
                .sendMessageWithAttachments("chat", "Hello", explicitClientMessageId = "draft")
            assertEquals(PendingMessageDelivery.Queued, queued.pendingDelivery)
            val posts = mutableListOf<TransportRequest>()
            var records = emptyList<Message>()
            val transport = ApiTransport { request ->
                when {
                    request.path == "/api/v1/me" -> TransportResponse(200, body = """{"id":"person"}""".toByteArray())
                    request.method == "GET" -> ok(MessagePage.serializer(), when {
                        "cursor=older" in request.path -> MessagePage(items = records)
                        records.isNotEmpty() -> MessagePage(items = emptyList(), nextCursor = "older")
                        else -> MessagePage(items = emptyList())
                    })
                    else -> {
                        posts += request
                        when (posts.size) {
                            1 -> throw IOException("Response lost")
                            2 -> TransportResponse(200)
                            3 -> ok(MessageSent.serializer(), MessageSent("id", "other", "chat", at(1)))
                            4 -> ok(MessageSent.serializer(), MessageSent("id", "draft", "other", at(1)))
                            else -> TransportResponse(409)
                        }
                    }
                }
            }
            assertEquals(0, ConversationAndBoardCoordinator("org", store, { transport }).flushPendingConversationsQueue())
            val reopened = InstallationStore(vault, directory)
            val coordinator = ConversationAndBoardCoordinator("org", reopened, { transport })
            val other = ConversationAndBoardCoordinator("other", reopened, { null })
            other.sendMessageWithAttachments("chat", "Other", explicitClientMessageId = "draft")
            repeat(4) {
                assertEquals(0, coordinator.flushPendingConversationsQueue())
                assertEquals(PendingMessageDelivery.Unconfirmed, coordinator.readCachedMessages("chat").single().pendingDelivery)
            }
            assertEquals(5, posts.size)
            assertEquals(1, posts.map { it.idempotencyKey }.distinct().size)
            assertTrue(posts.all { it.body!!.contentEquals(posts.first().body!!) })
            assertFalse(coordinator.hasAutomaticallyRetriablePrompts())
            val record = Message(id = "record", conversationId = "chat", kind = "person", at = at(2), text = "Hello",
                sentIds = listOf("v1-8a86d6161e9b67163520338dd60783a658005de6"))
            records = listOf(record.copy(conversationId = "other"))
            assertTrue(coordinator.refreshConversationMessages("chat").single().pendingSend)
            records = listOf(record)
            repeat(2) {
                val merged = coordinator.refreshConversationMessages("chat").single()
                assertFalse(merged.pendingSend)
                assertEquals("record", merged.id)
                assertEquals("draft", merged.clientMessageId)
            }
            assertEquals(0, coordinator.pendingPromptCount())
            assertEquals(1, other.pendingPromptCount())
            assertEquals("Other", other.readCachedMessages("chat").single().text)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `sent acknowledgement and transcript merge in either order`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-sent-message").toFile()
        try {
            for (transcriptFirst in listOf(false, true)) {
                val connectionId = "org-sent-$transcriptFirst"
                val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, connectionId))
                store.addConnection(connection(connectionId, InstallationConnection.Kind.ORGANISATION, "https://acme.lumenbox.example"))
                val transcript = Message(
                    id = "m_transcript", conversationId = "conv_1", kind = "person",
                    at = at(2), text = "Hello", sentIds = listOf("v1_ack"),
                )
                val unrelated = transcript.copy(id = "m_other", at = at(1), sentIds = listOf("v1_other"))
                val grouped = transcript.copy(sentIds = listOf("v1_ack", "v1_next"))
                var serverRow = transcript
                lateinit var coordinator: ConversationAndBoardCoordinator
                val transport = ApiTransport { req ->
                    when {
                        req.method == "GET" -> ok(MessagePage.serializer(), MessagePage(items = listOf(unrelated, serverRow)))
                        req.path.startsWith("/api/v1/uploads?") -> {
                            val name = req.path.substringAfter("name=")
                            if (name == "next.png") {
                                coordinator.applyConversationStreamFrame(
                                    "conv_1", SseFrame(event = "sent", data = """{"kind":"sent","sent":{"id":"v1_ack"}}"""),
                                )
                                val beforeNextAck = coordinator.refreshConversationMessages("conv_1")
                                val earlier = beforeNextAck.single { it.id == transcript.id }
                                assertEquals(listOf("att_first.png"), earlier.attachments.map { it.id })
                                val later = beforeNextAck.single { it.clientMessageId == "cmsg_next" }
                                assertTrue(later.pendingSend)
                                assertEquals(listOf("local:next.png"), later.attachments.map { it.id })
                            }
                            ok(
                                Upload.serializer(),
                                Upload(id = "att_$name", conversationId = "conv_1", name = name, mimeType = "image/png", kind = "image", sizeBytes = 1, expiresAt = at(100)),
                            )
                        }
                        req.method == "POST" -> {
                            val request = json.decodeFromString(SendMessage.serializer(), String(req.body!!, StandardCharsets.UTF_8))
                            val next = request.clientMessageId == "cmsg_next"
                            if (next) serverRow = grouped
                            if (transcriptFirst) {
                                val beforeAck = coordinator.refreshConversationMessages("conv_1")
                                assertTrue(beforeAck.any { it.pendingSend })
                                assertTrue(beforeAck.any { it.id == transcript.id })
                            }
                            ok(
                                MessageSent.serializer(),
                                MessageSent(
                                    messageId = if (next) "v1_next" else "v1_ack",
                                    clientMessageId = request.clientMessageId,
                                    conversationId = "conv_1",
                                    acceptedAt = at(3),
                                ),
                            )
                        }
                        else -> error("Unexpected request: ${req.method} ${req.path}")
                    }
                }
                coordinator = ConversationAndBoardCoordinator(connectionId, store, transportProvider = { transport })

                fun file(name: String) = LocalUploadAttachment(name, name, "image/png", AttachmentMediaKind.IMAGE, byteArrayOf(1))
                val sent = coordinator.sendMessageWithAttachments("conv_1", "Hello", listOf(file("first.png")), "cmsg_fixed")
                assertEquals(if (transcriptFirst) transcript.id else "v1_ack", sent.id)
                val merged = if (transcriptFirst) coordinator.readCachedMessages("conv_1") else coordinator.refreshConversationMessages("conv_1")
                assertEquals(listOf(unrelated.id, transcript.id), merged.map { it.id })
                assertEquals(listOf("v1_ack"), merged.last().sentIds)
                assertEquals("cmsg_fixed", merged.last().clientMessageId)
                assertFalse(merged.last().pendingSend)
                assertEquals(merged, coordinator.refreshConversationMessages("conv_1"))

                val nextSent = coordinator.sendMessageWithAttachments("conv_1", "Again", listOf(file("next.png")), "cmsg_next")
                assertFalse(nextSent.pendingSend)
                val combined = coordinator.refreshConversationMessages("conv_1")
                assertEquals(listOf(unrelated.id, transcript.id), combined.map { it.id })
                assertEquals(grouped.sentIds, combined.last().sentIds)
                assertEquals(listOf("att_first.png", "att_next.png"), combined.last().attachments.map { it.id })
                assertEquals(combined, coordinator.refreshConversationMessages("conv_1"))
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ---- 4. Board and deliverables ----

    @Test
    fun `the board has the contract's columns and a deliverable's link is refreshed on expiry and fetched through the installation`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2257-deliverable").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, File(tmpDir, "store"))
            store.addConnection(connection("org-board", InstallationConnection.Kind.ORGANISATION, "https://board.lumenbox.example"))

            var now = Instant.parse("2026-11-27T21:00:00Z")
            var ticketCounter = 0
            val fetched = mutableListOf<String>()

            val transport = ApiTransport { req ->
                when {
                    req.path.startsWith("/api/v1/board") -> ok(
                        Board.serializer(),
                        Board(
                            columns = listOf(
                                BoardColumn(id = "review", title = "待验收", total = 2, cards = listOf(
                                    work("wrk_9", "Audit report", "review", waitsOnMe = true, deliverableIds = listOf("dlv_42"))
                                        .copy(deliverables = listOf(DeliverableRef(
                                            id = "dlv_42", name = "audit-summary.md", sizeBytes = 20L,
                                            at = now.atOffset(ZoneOffset.UTC),
                                        ))),
                                )),
                                BoardColumn(id = "dropped", title = "已放弃", total = 0, cards = emptyList()),
                            )
                        ),
                    )
                    req.path == "/api/v1/deliverables/dlv_42" -> {
                        ticketCounter += 1
                        ok(Deliverable.serializer(), deliverable("dlv_42", "wrk_9", "audit-summary.md", "tok_$ticketCounter", now.plusSeconds(120).atOffset(ZoneOffset.UTC)))
                    }
                    req.path.startsWith("/api/v1/deliverables/dlv_42/content") -> {
                        fetched.add(req.path)
                        TransportResponse(200, emptyMap(), "# Summary\n- All checks green".toByteArray(StandardCharsets.UTF_8))
                    }
                    else -> TransportResponse(404)
                }
            }

            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-board",
                store = store,
                transportProvider = { transport },
                clock = { now },
                serverOriginProvider = { "https://board.lumenbox.example" },
            )

            val board = coordinator.refreshBoard()
            assertEquals(listOf("review", "dropped"), board.columns.map { it.id })
            assertEquals(2, board.columns.first().total)
            assertEquals(OpenEnum.Known(WorkStateKind.REVIEW, "review"), board.columns.first().cards.single().state)
            assertTrue(board.columns.first().cards.single().waitsOnMe)

            // `Deliverable.url` is a path on the server; with the origin known it is made absolute for the browser.
            val boardFile = board.columns.first().cards.single().deliverables.single()
            val firstTicket = coordinator.resolveDeliverablePreview(boardFile.id)
            assertEquals("https://board.lumenbox.example/api/v1/deliverables/dlv_42/content?link=tok_1", firstTicket.url)
            assertEquals("audit-summary.md", firstTicket.title)
            assertEquals(1, ticketCounter)

            // Within validity window (30s later): reuses the ticket without a network call
            now = now.plusSeconds(30)
            val cachedTicket = coordinator.resolveDeliverablePreview("dlv_42")
            assertEquals(firstTicket.url, cachedTicket.url)
            assertEquals(1, ticketCounter)

            // Past expiry (110s later, within 15s safety skew of 120s TTL): a fresh link is asked for.
            now = now.plusSeconds(80)
            val refreshedTicket = coordinator.resolveDeliverablePreview("dlv_42")
            assertEquals("https://board.lumenbox.example/api/v1/deliverables/dlv_42/content?link=tok_2", refreshedTicket.url)
            assertEquals(2, ticketCounter)

            // The bytes come through this installation's own transport, as a path.
            assertEquals("# Summary\n- All checks green", String(coordinator.downloadDeliverable(refreshedTicket), StandardCharsets.UTF_8))
            assertEquals(null, coordinator.readMarkdownPreview(refreshedTicket.copy(sizeBytes = 1_000_000)))
            assertEquals(null, coordinator.readMarkdownPreview(refreshedTicket.copy(id = "dlv_other")))
            assertEquals(null, coordinator.readMarkdownPreview(refreshedTicket.copy(url = "https://example.org/report.md")))
            assertEquals(listOf("/api/v1/deliverables/dlv_42/content?link=tok_2"), fetched)
            assertEquals("# Summary\n- All checks green", coordinator.readMarkdownPreview(refreshedTicket))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ---- 5. The global event stream ----

    @Test
    fun `the global event stream follows change events with Last-Event-ID, takes ready, and reloads on reset`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2257-events").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, File(tmpDir, "store"))
            store.addConnection(connection("org-events", InstallationConnection.Kind.ORGANISATION, "https://events.lumenbox.example"))

            val seenLastEventIds = mutableListOf<String?>()
            val seenPaths = mutableListOf<String>()
            var streamRound = 0
            val transport = ApiTransport { req ->
                seenPaths.add(req.path)
                when {
                    req.path.startsWith("/api/v1/inbox") -> ok(InboxPage.serializer(), InboxPage(items = listOf(approvalItem(id = "approval:inb_live_1", title = "Run migration"))))
                    req.path == "/api/v1/deliverables/deliv_live_9" -> ok(Deliverable.serializer(), deliverable("deliv_live_9", "wrk_5", "migration.sql", "l9", at(1_764_280_000L)))
                    req.path.startsWith("/api/v1/board") -> ok(Board.serializer(), Board(columns = emptyList()))
                    req.path.startsWith("/api/v1/work?") -> ok(WorkPage.serializer(), WorkPage(items = emptyList()))
                    req.path.startsWith("/api/v1/conversations?") -> ok(ConversationPage.serializer(), ConversationPage(items = emptyList()))
                    else -> TransportResponse(404)
                }
            }
            val sseConnector = LiveSseConnector { target, path, lastEventId ->
                assertEquals(StreamTarget.EVENTS, target)
                assertEquals("/api/v1/events", path)
                seenLastEventIds.add(lastEventId)
                streamRound += 1
                kotlinx.coroutines.flow.flow {
                    when (streamRound) {
                        1 -> {
                            emit(SseFrame(id = "103", event = "change", data = json.encodeToString(ChangeRecord.serializer(), change(103, "inbox", "approval:inb_live_1"))))
                            emit(SseFrame(id = "104", event = "added-later", data = """{"kind":"added-later"}"""))
                        }
                        2 -> {
                            emit(SseFrame(id = "107", event = "change", data = json.encodeToString(ChangeRecord.serializer(), change(107, "deliverable", "deliv_live_9", workId = "wrk_5"))))
                            emit(SseFrame(id = "200", event = "ready", data = ""))
                        }
                        else -> {
                            emit(SseFrame(id = "300", event = "reset", data = """{"durableSeq":300}"""))
                        }
                    }
                }
            }

            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-events",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { sseConnector },
            )

            // A `change` event is a `ChangeRecord`: its content is read, then the watermark is its seq.
            coordinator.collectGlobalEventsStream()
            assertEquals(listOf<String?>(null), seenLastEventIds)
            assertEquals(103L, coordinator.currentDurableSeq(), "an event this client does not know changes nothing")
            assertEquals(1, store.topLevelNeedsYouProjection().single().needsYouCount)

            // Reconnects with Last-Event-ID: the last position, kept from the events' ids.
            coordinator.collectGlobalEventsStream()
            assertEquals(listOf<String?>(null, "104"), seenLastEventIds)
            assertEquals("migration.sql", coordinator.readCachedDeliverables().single().title)
            assertEquals(200L, coordinator.currentDurableSeq(), "`ready` names the newest position")

            coordinator.collectGlobalEventsStream()
            assertEquals(listOf<String?>(null, "104", "200"), seenLastEventIds)
            assertEquals(300L, coordinator.currentDurableSeq())
            assertTrue(seenPaths.any { it.startsWith("/api/v1/board") }, "a `reset` reads everything again")
            assertTrue(seenPaths.any { it.startsWith("/api/v1/conversations?") })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `organisation global events resume after EOF and read errors and catch up missed inbox changes`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-events-recovery").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-events-recovery", InstallationConnection.Kind.ORGANISATION, "https://events.lumenbox.example"))

            val seenLastEventIds = mutableListOf<String?>()
            val seenPaths = mutableListOf<String>()
            var inboxReads = 0
            var streamAttempt = 0
            var catchUps = 0
            var streamCancelled = false
            val missedInboxChange = change(104, "inbox", "approval:inb_missed")
            val transport = ApiTransport { req ->
                seenPaths.add(req.path)
                when {
                    req.path == "/api/v1/changes?since=103" -> ok(
                        Changes.serializer(),
                        Changes(items = listOf(missedInboxChange), durableSeq = 104, hasMore = false, reset = false),
                    )
                    req.path == "/api/v1/changes?since=104" -> ok(
                        Changes.serializer(),
                        Changes(items = emptyList(), durableSeq = 104, hasMore = false, reset = false),
                    )
                    req.path.startsWith("/api/v1/inbox") -> {
                        inboxReads += 1
                        ok(InboxPage.serializer(), InboxPage(items = listOf(approvalItem(id = "approval:inb_missed", title = "Review release"))))
                    }
                    else -> TransportResponse(404)
                }
            }
            val event103 = json.encodeToString(ChangeRecord.serializer(), change(103, "agent", "ag_1"))
            val event104 = json.encodeToString(ChangeRecord.serializer(), missedInboxChange)
            val connector = LiveSseConnector { target, path, lastEventId ->
                assertEquals(StreamTarget.EVENTS, target)
                assertEquals("/api/v1/events", path)
                seenLastEventIds.add(lastEventId)
                streamAttempt += 1
                when (streamAttempt) {
                    1 -> kotlinx.coroutines.flow.flow {
                        emit(SseFrame(id = "103", event = "change", data = event103))
                    }
                    2 -> kotlinx.coroutines.flow.flow<SseFrame> {
                        throw IOException("transient stream read failure")
                    }
                    else -> kotlinx.coroutines.flow.flow {
                        try {
                            emit(SseFrame(id = "104", event = "change", data = event104))
                            awaitCancellation()
                        } finally {
                            streamCancelled = true
                        }
                    }
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-events-recovery",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )

            val job = launch {
                coordinator.collectOrganisationGlobalEventsStreamWithRecovery(
                    onDurableCatchUp = { catchUps += 1 },
                )
            }
            runCurrent()
            assertEquals(1, streamAttempt)
            assertEquals(0, store.topLevelNeedsYouProjection().single().needsYouCount)

            testScheduler.advanceTimeBy(1_000)
            runCurrent()
            assertEquals(2, streamAttempt)
            assertTrue("/api/v1/changes?since=103" in seenPaths)
            assertEquals(1, store.topLevelNeedsYouProjection().single().needsYouCount)

            testScheduler.advanceTimeBy(2_000)
            runCurrent()
            assertEquals(listOf(null, "103", "103"), seenLastEventIds)
            assertTrue("/api/v1/changes?since=104" in seenPaths)
            assertEquals(104L, coordinator.currentDurableSeq())
            assertEquals(1, store.topLevelNeedsYouProjection().single().needsYouCount)
            assertEquals(2, catchUps)
            assertEquals(2, inboxReads, "catch-up and replayed event both update one cached item")

            job.cancelAndJoin()
            testScheduler.advanceTimeBy(60_000)
            runCurrent()
            assertTrue(streamCancelled)
            assertEquals(3, streamAttempt, "cancellation prevents another reconnect")
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `organisation event recovery delivers the recorded refusal once and refreshes the inbox`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-reconnect-decision").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), tmpDir)
            val conn = connection("org", InstallationConnection.Kind.ORGANISATION, "https://events.lumenbox.example")
            store.addConnection(conn)
            val item = approvalItem(id = "approval:inb_1", title = "Review fixture")
            val approval = InboxDecisionItem.from(item) as InboxDecisionItem.ToolApproval
            var online = true
            val delivered = mutableListOf<TransportRequest>()
            val transport = ApiTransport { req ->
                if (!online) throw IOException("test network unavailable")
                when {
                    req.path.startsWith("/api/v1/changes?since=") -> ok(
                        Changes.serializer(),
                        Changes(items = emptyList(), durableSeq = 1, hasMore = false, reset = false),
                    )
                    req.path.startsWith("/api/v1/inbox") -> ok(
                        InboxPage.serializer(),
                        InboxPage(items = if (delivered.isEmpty()) listOf(item) else emptyList()),
                    )
                    req.method == "POST" -> {
                        delivered += req
                        TransportResponse(200)
                    }
                    else -> error("Unexpected request: ${req.path}")
                }
            }
            val inbox = NeedsYouInboxCoordinator(conn.id, store, { transport }, organisationSessionId = conn.connId)
            assertEquals(listOf(item.id), inbox.refreshInbox().map { it.id })
            online = false
            val failure = runCatching { inbox.submitToolApproval(approval, ToolApprovalDecision.Deny("Harmless refusal")) }
            assertTrue(failure.exceptionOrNull() is IOException)
            val outbox = store.openOfflineStore(conn.id)
            val queued = outbox.pendingOutboundActions().single()
            assertEquals(conn.connId, queued.organisationSessionId)
            var streamAttempts = 0
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = conn.id,
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = {
                    LiveSseConnector { _, _, _ ->
                        kotlinx.coroutines.flow.flow {
                            streamAttempts += 1
                            if (streamAttempts <= 2) throw IOException("test stream dropped")
                            awaitCancellation()
                        }
                    }
                },
            )
            var reads = 0
            val job = launch {
                coordinator.collectOrganisationGlobalEventsStreamWithRecovery(onDurableCatchUp = {
                    inbox.replayDecisionsAfterReconnect()?.let {
                        assertEquals(setOf(item.id), it.deliveredItemIds)
                        assertEquals(emptyList<InboxDecisionItem>(), it.items)
                        reads += 1
                    }
                })
            }
            runCurrent()
            testScheduler.advanceTimeBy(1_000)
            runCurrent()
            assertTrue(delivered.isEmpty())
            assertEquals(queued, outbox.pendingOutboundActions().single())

            online = true
            testScheduler.advanceTimeBy(6_000)
            runCurrent()
            val sent = delivered.single()
            assertEquals(queued.path, sent.path)
            assertEquals(queued.idempotencyKey, sent.idempotencyKey)
            val body = sent.body!!.toString(StandardCharsets.UTF_8)
            assertEquals(queued.payloadJson, body)
            val decision = json.decodeFromString(ApprovalDecision.serializer(), body)
            assertEquals("deny", decision.decision)
            assertNull(decision.scope)
            assertNull(decision.stepUp)
            assertEquals(0, outbox.pendingOutboundCount())
            assertEquals(0, store.findById(conn.id)?.needsYouCount)
            assertEquals(1, reads)
            assertEquals(3, streamAttempts)
            job.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `old and unknown sessions cannot send or block current session decisions on reconnect`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-reconnect-session").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), tmpDir)
            val conn = connection("org", InstallationConnection.Kind.ORGANISATION, "https://events.lumenbox.example")
            store.addConnection(conn)
            val delivered = mutableListOf<TransportRequest>()
            val transport = ApiTransport { req ->
                when {
                    req.method == "POST" -> {
                        delivered += req
                        TransportResponse(200)
                    }
                    req.path.startsWith("/api/v1/inbox") -> ok(InboxPage.serializer(), InboxPage(items = emptyList()))
                    else -> error("Unexpected request: ${req.path}")
                }
            }
            val inbox = NeedsYouInboxCoordinator(conn.id, store, { transport }, organisationSessionId = conn.connId)
            val outbox = store.openOfflineStore(conn.id)
            for ((index, owner) in listOf(null, "previous-session", conn.connId).withIndex()) {
                outbox.enqueueOutboundAction(
                    OutboundActionDraft(
                        idempotencyKey = "idem-$index",
                        clientMessageId = "dec-$index",
                        kind = "tool_approval",
                        path = "/api/v1/approvals/appr_$index",
                        payloadJson = """{"decision":"deny"}""",
                        enqueuedAtEpochMillis = 1,
                        organisationSessionId = owner,
                    ),
                )
            }
            assertEquals(emptyList<InboxDecisionItem>(), inbox.replayDecisionsAfterReconnect()!!.items)
            assertEquals(listOf("idem-2"), delivered.map { it.idempotencyKey })
            assertEquals(listOf("dec-0", "dec-1"), outbox.pendingOutboundActions().map { it.clientMessageId })

            outbox.acknowledgeOutboundAction("dec-0")
            outbox.enqueueOutboundAction(
                OutboundActionDraft("idem-manual", "dec-manual", "tool_approval", "/api/v1/approvals/appr_manual",
                    """{"decision":"deny"}""", 2, organisationSessionId = conn.connId),
            )
            assertEquals(1, inbox.flushPendingDecisions())
            assertEquals(listOf("idem-2", "idem-manual"), delivered.map { it.idempotencyKey })

            store.addConnection(conn.copy(connId = "replacement-session"))
            assertNull(inbox.replayDecisionsAfterReconnect())
            assertEquals(listOf("dec-1"), outbox.pendingOutboundActions().map { it.clientMessageId })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `organisation events catch up completed work after the network closes a TLS handshake`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-events-tls-drop").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-events-tls", InstallationConnection.Kind.ORGANISATION, "https://events.lumenbox.example"))
            val ending = work("ending", "Finish note", "doing")
            val ongoing = work("ongoing", "Other active task", "doing")
            var catchUps = 0
            val cursors = mutableListOf<String?>()
            val transport = ApiTransport { req ->
                when {
                    req.path.startsWith("/api/v1/work?") ->
                        ok(WorkPage.serializer(), WorkPage(items = listOf(ending, ongoing)))
                    req.path == "/api/v1/changes?since=7" -> {
                        catchUps += 1
                        if (catchUps == 1) throw SSLHandshakeException("Connection closed by peer").apply { initCause(EOFException()) }
                        ok(Changes.serializer(), Changes(items = listOf(change(8, "work", ending.id)), durableSeq = 8, hasMore = false, reset = false))
                    }
                    req.path == "/api/v1/work/${ending.id}" ->
                        ok(Work.serializer(), ending.copy(state = "done"))
                    else -> error("Unexpected request ${req.path}")
                }
            }
            val connector = LiveSseConnector { target, path, lastEventId ->
                assertEquals(StreamTarget.EVENTS, target)
                assertEquals("/api/v1/events", path)
                cursors += lastEventId
                if (cursors.size == 1) {
                    kotlinx.coroutines.flow.flow { emit(SseFrame(id = "7", event = "ready", data = "")) }
                } else {
                    kotlinx.coroutines.flow.flow { awaitCancellation() }
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-events-tls",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )
            coordinator.refreshWorkItems()
            val collector = async { runCatching { coordinator.collectOrganisationGlobalEventsStreamWithRecovery() } }

            runCurrent()
            assertEquals(2, AgentWork.unfinished(coordinator.readCachedWorkItems()).size)
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(1, catchUps)
            assertEquals(listOf<String?>(null), cursors, "catch-up must succeed before opening the stream")
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals(2, catchUps)
            assertTrue(collector.isActive)
            assertEquals(listOf(null, "7"), cursors)
            assertEquals(8L, coordinator.currentDurableSeq())
            assertEquals(listOf(ongoing.id), AgentWork.unfinished(coordinator.readCachedWorkItems()).map { it.id })
            collector.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `organisation events do not retry a rejected certificate`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-events-tls-certificate").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-events-cert", InstallationConnection.Kind.ORGANISATION, "https://events.lumenbox.example"))
            val rejected = SSLHandshakeException("Certificate rejected").apply { initCause(CertificateException()) }
            var streamAttempts = 0
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                kotlinx.coroutines.flow.flow { throw rejected }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-events-cert",
                store = store,
                transportProvider = { ApiTransport { error("Must not catch up after certificate rejection") } },
                sseConnectorProvider = { connector },
            )

            val failure = runCatching { coordinator.collectOrganisationGlobalEventsStreamWithRecovery() }.exceptionOrNull()
            assertTrue(failure === rejected)
            assertEquals(1, streamAttempts)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `organisation durable changes invalidate the cached directory only when it changes`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-directory-recovery").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-directory-recovery", InstallationConnection.Kind.ORGANISATION, "https://directory.lumenbox.example"))
            val first = Conversation(id = "c1", agentId = "ag_1", agentName = "Builder", kind = "main", title = "First", running = false, canWrite = true)
            val second = Conversation(id = "c2", agentId = "ag_1", agentName = "Builder", kind = "chat", title = "Second", running = false, canWrite = true)
            val listed = mutableListOf<Conversation>()
            val eventSecond = json.encodeToString(ChangeRecord.serializer(), change(2, "conversation", "c2"))
            var changeRequests = 0
            var streamAttempts = 0
            val transport = ApiTransport { req ->
                when {
                    req.path.startsWith("/api/v1/changes?since=") -> {
                        changeRequests += 1
                        if (changeRequests == 1) {
                            listed += first
                            ok(Changes.serializer(), Changes(items = listOf(change(1, "conversation", "c1")), durableSeq = 1, hasMore = false, reset = false))
                        } else {
                            ok(Changes.serializer(), Changes(items = emptyList(), durableSeq = 1, hasMore = false, reset = false))
                        }
                    }
                    req.path.startsWith("/api/v1/conversations?") -> ok(ConversationPage.serializer(), ConversationPage(items = listed.toList()))
                    req.path.startsWith("/api/v1/conversations/c1/messages") || req.path.startsWith("/api/v1/conversations/c2/messages") ->
                        ok(MessagePage.serializer(), MessagePage(items = emptyList()))
                    else -> TransportResponse(404)
                }
            }
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                when (streamAttempts) {
                    1 -> kotlinx.coroutines.flow.flow {
                        emit(SseFrame(id = "0", event = "ready", data = ""))
                        throw IOException("stream disconnected")
                    }
                    else -> kotlinx.coroutines.flow.flow {
                        listed += second
                        emit(SseFrame(id = "2", event = "change", data = eventSecond))
                        awaitCancellation()
                    }
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-directory-recovery",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )
            val invalidatedDirectories = mutableListOf<List<String>>()
            val job = launch {
                coordinator.collectOrganisationGlobalEventsStreamWithRecovery(
                    onConversationDirectoryChanged = {
                        invalidatedDirectories += coordinator.readCachedConversations().map { it.id }
                    },
                )
            }

            runCurrent()
            assertTrue(invalidatedDirectories.isEmpty(), "a ready event without a directory change does not invalidate the list")
            testScheduler.advanceTimeBy(1_000)
            runCurrent()
            assertEquals(listOf(listOf("c1"), listOf("c1", "c2")), invalidatedDirectories)

            job.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `organisation conversation reconnect catches up once and isolates a switched installation`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-conversation-recovery").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-one", InstallationConnection.Kind.ORGANISATION, "https://one.lumenbox.example"))
            store.addConnection(connection("org-two", InstallationConnection.Kind.ORGANISATION, "https://two.lumenbox.example"))

            val initialMessage = agentMessage("m_existing", "c1", "before disconnect", 1)
            val remoteMessage = agentMessage("m_remote", "c1", "completed while offline", 2)
            var remoteComplete = false
            val firstMessageReads = mutableListOf<String>()
            val firstTransport = ApiTransport { req ->
                firstMessageReads.add(req.path)
                if (req.path.startsWith("/api/v1/conversations/c1/messages")) {
                    val items = if (remoteComplete) listOf(initialMessage, remoteMessage) else listOf(initialMessage)
                    ok(MessagePage.serializer(), MessagePage(items = items))
                } else {
                    TransportResponse(404)
                }
            }
            var firstStreamAttempts = 0
            var firstStreamCancelled = false
            val firstConnector = LiveSseConnector { target, path, lastEventId ->
                assertEquals(StreamTarget.CONVERSATION_STREAM, target)
                assertEquals("/api/v1/conversations/c1/stream", path)
                assertNull(lastEventId)
                firstStreamAttempts += 1
                if (firstStreamAttempts == 1) {
                    kotlinx.coroutines.flow.flow<SseFrame> { throw IOException("transient conversation stream failure") }
                } else {
                    kotlinx.coroutines.flow.flow {
                        try {
                            awaitCancellation()
                        } finally {
                            firstStreamCancelled = true
                        }
                    }
                }
            }
            val firstCoordinator = ConversationAndBoardCoordinator(
                connectionId = "org-one",
                store = store,
                transportProvider = { firstTransport },
                sseConnectorProvider = { firstConnector },
            )
            assertEquals(listOf("m_existing"), firstCoordinator.refreshConversationMessages("c1", requireConnection = true).map { it.id })
            remoteComplete = true
            val observedMessages = mutableListOf<List<String>>()
            val firstJob = launch {
                firstCoordinator.collectOrganisationConversationStreamWithRecovery("c1") {
                    observedMessages.add(firstCoordinator.readCachedMessages("c1").map { message -> message.id })
                }
            }

            runCurrent()
            assertEquals(1, firstStreamAttempts)
            testScheduler.advanceTimeBy(1_000)
            runCurrent()
            assertEquals(2, firstStreamAttempts)
            assertEquals(listOf("m_existing", "m_remote"), firstCoordinator.readCachedMessages("c1").map { it.id })
            assertEquals(2, firstMessageReads.size, "the durable messages are fetched once on recovery")
            assertTrue(observedMessages.contains(listOf("m_existing", "m_remote")))

            firstJob.cancelAndJoin()
            testScheduler.advanceTimeBy(10_000)
            runCurrent()
            assertTrue(firstStreamCancelled)
            assertEquals(2, firstStreamAttempts, "leaving the conversation cancels retries")

            val otherMessage = agentMessage("m_other", "c2", "other organisation", 3)
            val secondTransport = ApiTransport { req ->
                if (req.path.startsWith("/api/v1/conversations/c2/messages")) {
                    ok(MessagePage.serializer(), MessagePage(items = listOf(otherMessage)))
                } else {
                    TransportResponse(404)
                }
            }
            var secondStreamAttempts = 0
            var secondStreamCancelled = false
            val secondConnector = LiveSseConnector { target, path, lastEventId ->
                assertEquals(StreamTarget.CONVERSATION_STREAM, target)
                assertEquals("/api/v1/conversations/c2/stream", path)
                assertNull(lastEventId)
                secondStreamAttempts += 1
                kotlinx.coroutines.flow.flow {
                    try {
                        awaitCancellation()
                    } finally {
                        secondStreamCancelled = true
                    }
                }
            }
            val secondCoordinator = ConversationAndBoardCoordinator(
                connectionId = "org-two",
                store = store,
                transportProvider = { secondTransport },
                sseConnectorProvider = { secondConnector },
            )
            secondCoordinator.refreshConversationMessages("c2", requireConnection = true)
            val secondJob = launch { secondCoordinator.collectOrganisationConversationStreamWithRecovery("c2") }
            runCurrent()
            assertEquals(1, secondStreamAttempts)
            assertEquals(listOf("m_other"), secondCoordinator.readCachedMessages("c2").map { it.id })
            assertEquals(listOf("m_existing", "m_remote"), firstCoordinator.readCachedMessages("c1").map { it.id })
            secondJob.cancelAndJoin()
            runCurrent()
            assertTrue(secondStreamCancelled)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `organisation global events propagate terminal HTTP errors instead of retrying`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-events-terminal-error").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-events-terminal", InstallationConnection.Kind.ORGANISATION, "https://events.lumenbox.example"))
            var streamAttempts = 0
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                kotlinx.coroutines.flow.flow { }
            }
            val terminalError = com.lumenopen.lumenbox.contract.ApiEnvelopeException(
                401,
                com.lumenopen.lumenbox.contract.ApiErrorEnvelope(code = "api-credential-invalid", error = "Sign in again"),
            )
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-events-terminal",
                store = store,
                transportProvider = { ApiTransport { throw terminalError } },
                sseConnectorProvider = { connector },
            )

            val failure = runCatching { coordinator.collectOrganisationGlobalEventsStreamWithRecovery() }.exceptionOrNull()
            assertTrue(failure === terminalError)
            assertEquals(1, streamAttempts)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `organisation SSE HTTP 503 opens again after transient proxy refusal`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-events-http-retry").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-events-http-retry", InstallationConnection.Kind.ORGANISATION, "https://events.lumenbox.example"))
            var streamAttempts = 0
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                if (streamAttempts == 1) {
                    kotlinx.coroutines.flow.flow<SseFrame> { throw HttpStatusException(503, "SSE stream failed with HTTP 503") }
                } else {
                    kotlinx.coroutines.flow.flow { awaitCancellation() }
                }
            }
            var changeRequests = 0
            val transport = ApiTransport {
                changeRequests += 1
                if (changeRequests == 1) {
                    TransportResponse(503)
                } else {
                    ok(Changes.serializer(), Changes(items = emptyList(), durableSeq = 0, hasMore = false, reset = false))
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-events-http-retry",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )
            var collectorError: Throwable? = null
            val job = launch {
                try {
                    coordinator.collectOrganisationGlobalEventsStreamWithRecovery()
                } catch (err: Throwable) {
                    collectorError = err
                }
            }

            runCurrent()
            assertEquals(1, streamAttempts)
            testScheduler.advanceTimeBy(3_000)
            runCurrent()
            assertEquals(2, streamAttempts, "a transient 503 must not terminate the collector")
            assertEquals(2, changeRequests, "the failed durable catch-up must be retried before reopening")
            assertNull(collectorError)
            job.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `organisation conversation SSE 503 retries a raw 503 during message catch up`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-conversation-http-retry").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-conversation-http-retry", InstallationConnection.Kind.ORGANISATION, "https://messages.lumenbox.example"))
            var messageRequests = 0
            val transport = ApiTransport { req ->
                if (req.path.startsWith("/api/v1/conversations/c1/messages")) {
                    messageRequests += 1
                    if (messageRequests == 1) TransportResponse(503)
                    else ok(MessagePage.serializer(), MessagePage(items = emptyList()))
                } else {
                    TransportResponse(404)
                }
            }
            var streamAttempts = 0
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                if (streamAttempts == 1) {
                    kotlinx.coroutines.flow.flow<SseFrame> { throw HttpStatusException(503, "SSE stream failed with HTTP 503") }
                } else {
                    kotlinx.coroutines.flow.flow { awaitCancellation() }
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-conversation-http-retry",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )
            var collectorError: Throwable? = null
            val job = launch {
                try {
                    coordinator.collectOrganisationConversationStreamWithRecovery("c1")
                } catch (err: Throwable) {
                    collectorError = err
                }
            }

            runCurrent()
            assertEquals(1, streamAttempts)
            testScheduler.advanceTimeBy(3_000)
            runCurrent()
            assertEquals(2, messageRequests)
            assertEquals(2, streamAttempts)
            assertNull(collectorError)
            job.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `organisation conversation retries when the network closes the TLS handshake during catch up`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-conversation-tls-drop").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-tls", InstallationConnection.Kind.ORGANISATION, "https://messages.lumenbox.example"))
            val checkpoint = agentMessage("m_checkpoint", "c1", "saved while disconnected", 2)
            var messageRequests = 0
            val transport = ApiTransport {
                messageRequests += 1
                if (messageRequests == 1) {
                    throw SSLHandshakeException("Connection closed by peer").apply { initCause(EOFException()) }
                }
                ok(MessagePage.serializer(), MessagePage(items = listOf(checkpoint)))
            }
            var streamAttempts = 0
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                kotlinx.coroutines.flow.flow<SseFrame> {
                    if (streamAttempts > 1) awaitCancellation()
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-tls",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )
            val collector = async { runCatching { coordinator.collectOrganisationConversationStreamWithRecovery("c1") } }

            runCurrent()
            assertEquals(1, streamAttempts)
            testScheduler.advanceTimeBy(1_000)
            runCurrent()
            assertEquals(1, messageRequests)
            assertEquals(1, streamAttempts, "catch up must finish before reopening the stream")
            testScheduler.advanceTimeBy(2_000)
            runCurrent()
            assertTrue(collector.isActive, "a TCP close during TLS handshake must not end chat recovery")
            assertEquals(2, messageRequests)
            assertEquals(2, streamAttempts)
            assertEquals(listOf(checkpoint.id), coordinator.readCachedMessages("c1").map { it.id })
            collector.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `organisation conversation does not retry a rejected certificate`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-conversation-tls-certificate").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-cert", InstallationConnection.Kind.ORGANISATION, "https://messages.lumenbox.example"))
            val rejected = SSLHandshakeException("Certificate rejected").apply { initCause(CertificateException()) }
            var streamAttempts = 0
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                kotlinx.coroutines.flow.flow<SseFrame> { throw rejected }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-cert",
                store = store,
                transportProvider = { ApiTransport { error("Must not catch up after certificate rejection") } },
                sseConnectorProvider = { connector },
            )

            val failure = runCatching { coordinator.collectOrganisationConversationStreamWithRecovery("c1") }.exceptionOrNull()
            assertTrue(failure === rejected)
            assertEquals(1, streamAttempts)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `completed reply catch up clears a stale partial draft before the next turn`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-conversation-draft-reconcile").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-draft-reconcile", InstallationConnection.Kind.ORGANISATION, "https://drafts.lumenbox.example"))
            var remoteCompleted = false
            val completedReply = agentMessage("m_completed", "c1", "complete answer", 2)
            val firstPageConversation = Conversation(id = "c2", agentId = "ag_1", agentName = "Builder", kind = "main", title = "Recent", running = false, canWrite = true)
            val selectedConversation = Conversation(id = "c1", agentId = "ag_1", agentName = "Builder", kind = "main", title = "Writer", running = false, canWrite = true)
            val conversationPageRequests = mutableListOf<String>()
            val transport = ApiTransport { req ->
                when {
                    req.path.startsWith("/api/v1/changes?") -> ok(
                        Changes.serializer(),
                        Changes(items = listOf(change(1, "message", "m_completed", conversationId = "c1")), durableSeq = 1, hasMore = false, reset = false),
                    )
                    req.path.startsWith("/api/v1/conversations?") -> {
                        conversationPageRequests += req.path
                        val page = if (req.path.contains("cursor=page-2")) {
                            ConversationPage(items = listOf(selectedConversation))
                        } else {
                            ConversationPage(items = listOf(firstPageConversation), nextCursor = "page-2")
                        }
                        ok(ConversationPage.serializer(), page)
                    }
                    req.path.startsWith("/api/v1/conversations/c1/messages") -> ok(
                        MessagePage.serializer(),
                        MessagePage(items = if (remoteCompleted) listOf(completedReply) else emptyList()),
                    )
                    else -> TransportResponse(404)
                }
            }
            var streamAttempts = 0
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                if (streamAttempts == 1) {
                    kotlinx.coroutines.flow.flow<SseFrame> { throw IOException("network lost during reply") }
                } else {
                    kotlinx.coroutines.flow.flow { awaitCancellation() }
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-draft-reconcile",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )
            coordinator.refreshConversationMessages("c1", requireConnection = true)
            coordinator.applyConversationStreamFrame(
                "c1",
                SseFrame(event = "text", data = """{"kind":"text","text":{"delta":"partial reply"}}"""),
            )
            remoteCompleted = true
            coordinator.syncDurableChanges()
            assertEquals(listOf("m_completed"), coordinator.readCachedMessages("c1").map { it.id })
            assertFalse(coordinator.readCachedConversations().any { it.id == "c1" }, "the selected conversation is beyond the cached first page")

            val job = launch { coordinator.collectOrganisationConversationStreamWithRecovery("c1") }
            runCurrent()
            testScheduler.advanceTimeBy(1_000)
            runCurrent()

            assertEquals(listOf("m_completed"), coordinator.readCachedMessages("c1").map { it.id })
            assertNull(coordinator.liveTurns.value["c1"], "the committed reply replaces its pre-outage partial draft")
            assertTrue(conversationPageRequests.any { it.contains("cursor=page-2") }, "recovery searches the next conversation page")
            coordinator.applyConversationStreamFrame(
                "c1",
                SseFrame(event = "text", data = """{"kind":"text","text":{"delta":"next turn"}}"""),
            )
            assertEquals("next turn", coordinator.liveTurns.value["c1"]?.responseText)
            job.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `readable conversation excluded from paginated directory keeps recovery alive`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-missing-conversation-recovery").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-missing-conversation", InstallationConnection.Kind.ORGANISATION, "https://missing.lumenbox.example"))
            val pageRequests = mutableListOf<String>()
            val completedReply = agentMessage("m_completed", "c1", "complete answer", 2)
            val transport = ApiTransport { req ->
                when {
                    req.path.startsWith("/api/v1/conversations/c1/messages") -> ok(
                        MessagePage.serializer(),
                        MessagePage(items = listOf(completedReply)),
                    )
                    req.path.startsWith("/api/v1/conversations?") -> {
                        pageRequests += req.path
                        val page = if (req.path.contains("cursor=page-2")) {
                            ConversationPage(items = emptyList())
                        } else {
                            ConversationPage(
                                items = listOf(Conversation(id = "c2", agentId = "ag_1", agentName = "Builder", kind = "main", title = "Recent", running = false, canWrite = true)),
                                nextCursor = "page-2",
                            )
                        }
                        ok(ConversationPage.serializer(), page)
                    }
                    else -> TransportResponse(404)
                }
            }
            var streamAttempts = 0
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                if (streamAttempts == 1) {
                    kotlinx.coroutines.flow.flow<SseFrame> { throw IOException("network lost during reply") }
                } else {
                    kotlinx.coroutines.flow.flow { awaitCancellation() }
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-missing-conversation",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )
            coordinator.applyConversationStreamFrame(
                "c1",
                SseFrame(event = "text", data = """{"kind":"text","text":{"delta":"partial reply"}}"""),
            )

            var collectorError: Throwable? = null
            val job = launch {
                try {
                    coordinator.collectOrganisationConversationStreamWithRecovery("c1")
                } catch (err: Throwable) {
                    collectorError = err
                }
            }
            runCurrent()
            assertEquals(1, streamAttempts)
            testScheduler.advanceTimeBy(1_000)
            runCurrent()

            assertFalse(job.isCompleted, "directory omission does not terminate a readable conversation")
            assertNull(collectorError)
            assertEquals(2, streamAttempts, "recovery opens the stream after the summary is unavailable")
            assertEquals(listOf("m_completed"), coordinator.readCachedMessages("c1").map { it.id })
            assertEquals("partial reply", coordinator.liveTurns.value["c1"]?.responseText)
            assertTrue(coordinator.liveTurns.value["c1"]?.isRunning == true, "without a running flag, preserve the draft")
            assertTrue(pageRequests.any { it.contains("cursor=page-2") }, "recovery searches all documented listing pages")
            job.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `message endpoint 404 remains terminal during recovery`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-missing-message-recovery").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-missing-message", InstallationConnection.Kind.ORGANISATION, "https://missing-message.lumenbox.example"))
            val messagePaths = mutableListOf<String>()
            val transport = ApiTransport { req ->
                messagePaths += req.path
                if (req.path.startsWith("/api/v1/conversations/c1/messages")) {
                    TransportResponse(404, emptyMap(), """{"code":"api-not-found","error":"no such thing","requestId":"r"}""".toByteArray())
                } else {
                    TransportResponse(404)
                }
            }
            var streamAttempts = 0
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                if (streamAttempts == 1) {
                    kotlinx.coroutines.flow.flow<SseFrame> { throw IOException("network lost during reply") }
                } else {
                    kotlinx.coroutines.flow.flow { awaitCancellation() }
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-missing-message",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )
            coordinator.applyConversationStreamFrame(
                "c1",
                SseFrame(event = "text", data = """{"kind":"text","text":{"delta":"partial reply"}}"""),
            )
            var collectorError: Throwable? = null
            val job = launch {
                try {
                    coordinator.collectOrganisationConversationStreamWithRecovery("c1")
                } catch (err: Throwable) {
                    collectorError = err
                }
            }
            runCurrent()
            assertEquals(1, streamAttempts)
            testScheduler.advanceTimeBy(1_000)
            runCurrent()

            assertTrue(job.isCompleted)
            assertTrue(collectorError is ConversationNotFoundException)
            assertEquals(1, streamAttempts, "authoritative message 404 stops recovery")
            assertTrue(messagePaths.any { it.startsWith("/api/v1/conversations/c1/messages") })
            job.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `organisation SSE terminal HTTP status propagates without retrying`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-events-terminal-sse").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-events-terminal-sse", InstallationConnection.Kind.ORGANISATION, "https://events.lumenbox.example"))
            var streamAttempts = 0
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                kotlinx.coroutines.flow.flow<SseFrame> { throw HttpStatusException(404, "SSE stream failed with HTTP 404") }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-events-terminal-sse",
                store = store,
                transportProvider = { ApiTransport { TransportResponse(404) } },
                sseConnectorProvider = { connector },
            )
            var collectorError: Throwable? = null
            val job = launch {
                try {
                    coordinator.collectOrganisationGlobalEventsStreamWithRecovery()
                } catch (err: Throwable) {
                    collectorError = err
                }
            }
            runCurrent()
            assertTrue(collectorError is HttpStatusException)
            assertEquals(404, (collectorError as HttpStatusException).statusCode)
            assertEquals(1, streamAttempts)
            job.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `reconnect preserves partial draft while conversation remains running`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-running-draft").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-running-draft", InstallationConnection.Kind.ORGANISATION, "https://running.lumenbox.example"))
            val firstSavedChunk = "Durable intermediate note."
            val secondSavedChunk = " Another durable chunk."
            val unsavedSuffix = "VALID-PARTIAL"
            val firstPageConversation = Conversation(id = "c2", agentId = "ag_1", agentName = "Builder", kind = "main", title = "Recent", running = false, canWrite = true)
            val selectedConversation = Conversation(id = "c1", agentId = "ag_1", agentName = "Builder", kind = "main", title = "Writer", running = true, canWrite = true)
            val conversationPageRequests = mutableListOf<String>()
            var messageReads = 0
            val transport = ApiTransport { req ->
                when {
                    req.path.startsWith("/api/v1/changes?") -> ok(
                        Changes.serializer(),
                        Changes(items = listOf(change(1, "message", "m_checkpoint_2", conversationId = "c1")), durableSeq = 1, hasMore = false, reset = false),
                    )
                    req.path.startsWith("/api/v1/conversations?") -> {
                        conversationPageRequests += req.path
                        val page = if (req.path.contains("cursor=page-2")) {
                            ConversationPage(items = listOf(selectedConversation))
                        } else {
                            ConversationPage(items = listOf(firstPageConversation), nextCursor = "page-2")
                        }
                        ok(ConversationPage.serializer(), page)
                    }
                    req.path.startsWith("/api/v1/conversations/c1/messages") -> {
                        messageReads += 1
                        ok(
                            MessagePage.serializer(),
                            MessagePage(items = listOf(
                                agentMessage("m_checkpoint_1", "c1", firstSavedChunk, 2),
                                agentMessage("m_checkpoint_2", "c1", secondSavedChunk, 3),
                            )),
                        )
                    }
                    else -> TransportResponse(404)
                }
            }
            var streamAttempts = 0
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                if (streamAttempts == 1) {
                    kotlinx.coroutines.flow.flow<SseFrame> { throw IOException("network lost during active reply") }
                } else {
                    kotlinx.coroutines.flow.flow {
                        emit(SseFrame(event = "message", data = """{"kind":"turn_snapshot","turnSnapshot":{"activeTurnId":"turn-running"}}"""))
                        awaitCancellation()
                    }
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-running-draft",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )
            coordinator.applyConversationStreamFrame(
                "c1",
                SseFrame(event = "message", data = """{"kind":"turn_snapshot","turnSnapshot":{"activeTurnId":"turn-running"}}"""),
            )
            coordinator.applyConversationStreamFrame(
                "c1",
                SseFrame(event = "text", data = """{"kind":"text","text":{"delta":"$firstSavedChunk$secondSavedChunk$unsavedSuffix","turnId":"turn-running"}}"""),
            )
            coordinator.syncDurableChanges()

            assertEquals(
                listOf("m_checkpoint_1", "m_checkpoint_2"),
                coordinator.readCachedMessages("c1").filter { it.kind == "agent" }.map { it.id },
            )
            assertEquals(firstSavedChunk + secondSavedChunk, coordinator.readCachedMessages("c1").filter { it.kind == "agent" }.joinToString("") { it.text })
            assertEquals(unsavedSuffix, coordinator.liveTurns.value["c1"]?.responseText)

            val job = launch { coordinator.collectOrganisationConversationStreamWithRecovery("c1") }
            runCurrent()
            testScheduler.advanceTimeBy(1_000)
            runCurrent()

            assertEquals(unsavedSuffix, coordinator.liveTurns.value["c1"]?.responseText)
            assertEquals(
                firstSavedChunk + secondSavedChunk + unsavedSuffix,
                coordinator.readCachedMessages("c1").filter { it.kind == "agent" }.joinToString("") { it.text } +
                    coordinator.liveTurns.value["c1"]?.responseText.orEmpty(),
            )
            assertEquals(
                listOf("m_checkpoint_1", "m_checkpoint_2"),
                coordinator.readCachedMessages("c1").filter { it.kind == "agent" }.map { it.id },
            )
            assertTrue(messageReads >= 2, "recovery refreshes the same durable chunks")
            assertEquals("turn-running", coordinator.liveTurns.value["c1"]?.turnId)
            assertTrue(coordinator.liveTurns.value["c1"]?.isRunning == true)
            assertTrue(conversationPageRequests.any { it.contains("cursor=page-2") }, "recovery finds the selected conversation on a later page")
            job.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `successful stop settles a disconnected turn but not a successor`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-turn-stop").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("personal-stop", InstallationConnection.Kind.PERSONAL_MAC, "https://relay.example"))
            var acknowledgement = CompletableDeferred<TransportResponse>()
            val stopResponse = ok(TurnStop.serializer(), TurnStop(conversationId = "c1", stopped = true, at = at(5)))
            val savedReply = agentMessage("m_done", "c1", "complete reply", 6)
            var committed = emptyList<Message>()
            val endAfterStop = CompletableDeferred<Unit>()
            var streamWithDraft = false
            val transport = ApiTransport { req ->
                when (req.path.substringBefore('?')) {
                    "/api/v1/conversations/c1/messages" -> ok(MessagePage.serializer(), MessagePage(items = committed))
                    "/api/v1/conversations/c1/stop" -> {
                        assertEquals("POST", req.method)
                        acknowledgement.await()
                    }
                    else -> error("Unexpected request: ${req.path}")
                }
            }
            val connector = LiveSseConnector { _, _, _ ->
                kotlinx.coroutines.flow.flow {
                    if (streamWithDraft) {
                        emit(SseFrame(data = """{"kind":"turn_snapshot","turnSnapshot":{"activeTurnId":"last"}}"""))
                        emit(SseFrame(data = """{"kind":"text","text":{"delta":"complete reply","turnId":"last"}}"""))
                        endAfterStop.await()
                        emit(SseFrame(data = """{"kind":"turn","turn":{"state":"ended","turnId":"last"}}"""))
                        awaitCancellation()
                    } else {
                        emit(SseFrame(data = """{"kind":"turn_snapshot","turnSnapshot":{"activeTurnId":"first"}}"""))
                    }
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "personal-stop",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )
            fun apply(data: String) = coordinator.applyConversationStreamFrame("c1", SseFrame(data = data))
            val running = coordinator.observeTurnRunning("c1")
            coordinator.collectConversationStream("c1") // Ends after the snapshot, before any draft or terminal event.
            assertEquals(true, running.first())
            assertNull(coordinator.liveTurns.value["c1"])

            val stop = launch(start = CoroutineStart.UNDISPATCHED) { coordinator.stopConversationTurn("c1") }
            assertEquals(true, running.first(), "the pending request must not clear the turn")
            acknowledgement.complete(stopResponse)
            stop.join()
            assertEquals(false, running.first(), "the acknowledgement settles the turn without a terminal frame")
            apply("""{"kind":"text","text":{"delta":"late","turnId":"first"}}""")
            assertNull(coordinator.liveTurns.value["c1"])

            apply("""{"kind":"turn","turn":{"state":"started","turnId":"second"}}""")
            acknowledgement = CompletableDeferred()
            val delayedStop = launch(start = CoroutineStart.UNDISPATCHED) { coordinator.stopConversationTurn("c1") }
            apply("""{"kind":"turn","turn":{"state":"started","turnId":"third"}}""")
            apply("""{"kind":"text","text":{"delta":"new reply","turnId":"third"}}""")
            acknowledgement.complete(stopResponse)
            delayedStop.join()
            assertEquals(true, running.first(), "a delayed acknowledgement cannot clear the newer turn")
            assertEquals("new reply", coordinator.liveTurns.value["c1"]?.responseText)
            assertEquals(true, coordinator.liveTurns.value["c1"]?.isRunning)
            apply("""{"kind":"turn","turn":{"state":"ended","turnId":"third"}}""")
            assertEquals(false, running.first())

            apply("""{"kind":"turn","turn":{"state":"started"}}""")
            acknowledgement = CompletableDeferred()
            val legacyStop = launch(start = CoroutineStart.UNDISPATCHED) { coordinator.stopConversationTurn("c1") }
            apply("""{"kind":"turn","turn":{"state":"ended"}}""")
            apply("""{"kind":"turn","turn":{"state":"started"}}""")
            acknowledgement.complete(stopResponse)
            legacyStop.join()
            assertEquals(true, running.first(), "two legacy turns without IDs are still distinct")
            assertEquals(true, coordinator.liveTurns.value["c1"]?.isRunning)

            streamWithDraft = true
            val stream = launch { coordinator.collectConversationStream("c1") }
            runCurrent()
            assertEquals(savedReply.text, coordinator.liveTurns.value["c1"]?.responseText)
            acknowledgement = CompletableDeferred(ok(TurnStop.serializer(), TurnStop(conversationId = "c1", stopped = false, at = at(7))))
            coordinator.stopConversationTurn("c1") // Host already finished; its terminal frame is still in flight.
            assertEquals(false, running.first())
            assertEquals(false, coordinator.liveTurns.value["c1"]?.isRunning)
            committed = listOf(savedReply)
            endAfterStop.complete(Unit)
            runCurrent()
            assertEquals(listOf(savedReply.id), coordinator.readCachedMessages("c1").map { it.id })
            assertNull(coordinator.liveTurns.value["c1"], "the final saved reply must replace the stopped-state draft")
            stream.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `turn snapshots preserve matching partials and fence stale buffered events`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-turn-snapshot").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-turn-snapshot", InstallationConnection.Kind.ORGANISATION, "https://turns.lumenbox.example"))
            var reconnectWithLegacyText = false
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-turn-snapshot",
                store = store,
                transportProvider = { ApiTransport { TransportResponse(404) } },
                sseConnectorProvider = {
                    LiveSseConnector { _, _, _ ->
                        kotlinx.coroutines.flow.flow {
                            if (reconnectWithLegacyText) {
                                emit(SseFrame(event = "text", data = """{"kind":"text","text":{"delta":"legacy"}}"""))
                            } else {
                                awaitCancellation()
                            }
                        }
                    }
                },
            )
            fun apply(data: String) = coordinator.applyConversationStreamFrame("c1", SseFrame(event = "message", data = data))
            val running = coordinator.observeTurnRunning("c1")

            assertNull(running.first())
            apply("""{"kind":"turn_snapshot","turnSnapshot":{"activeTurnId":"turn-one"}}""")
            assertNull(coordinator.liveTurns.value["c1"])
            assertEquals(true, running.first(), "an active snapshot is enough before any text or steps")
            apply("""{"kind":"text","text":{"delta":"partial","turnId":"turn-one"}}""")
            assertEquals("turn-one", coordinator.liveTurns.value["c1"]?.turnId)
            apply("""{"kind":"text","text":{"delta":" +legacy"}}""")
            apply("""{"kind":"step","step":{"phrase":"searching","state":"started"}}""")
            assertEquals("partial +legacy", coordinator.liveTurns.value["c1"]?.responseText, "an untagged text event continues the snapshot's active turn")
            assertEquals(1, coordinator.liveTurns.value["c1"]?.toolCalls?.size, "an untagged step event continues the snapshot's active turn")
            apply("""{"kind":"message","message":{"id":"m_intermediate"}}""")
            apply("""{"kind":"turn_snapshot","turnSnapshot":{"activeTurnId":"turn-one"}}""")
            assertEquals("partial +legacy", coordinator.liveTurns.value["c1"]?.responseText, "a reconnect to the same turn keeps its partial through durable messages")

            apply("""{"kind":"turn_snapshot","turnSnapshot":{"activeTurnId":"turn-two"}}""")
            assertNull(coordinator.liveTurns.value["c1"], "a new active turn replaces the old partial")
            apply("""{"kind":"turn","turn":{"state":"ended","turnId":"turn-one"}}""")
            assertEquals(true, running.first(), "a tagged completion for the old turn cannot clear an active snapshot")
            apply("""{"kind":"turn","turn":{"state":"started"}}""")
            apply("""{"kind":"text","text":{"delta":"stale","turnId":"turn-one"}}""")
            assertEquals("turn-two", coordinator.liveTurns.value["c1"]?.turnId, "an untagged start retains the snapshot's known identity")
            assertEquals("", coordinator.liveTurns.value["c1"]?.responseText, "a stale older turn cannot claim the current draft")
            apply("""{"kind":"text","text":{"delta":"new","turnId":"turn-two"}}""")
            assertEquals("new", coordinator.liveTurns.value["c1"]?.responseText)
            apply("""{"kind":"turn_snapshot","turnSnapshot":{}}""")
            assertNull(coordinator.liveTurns.value["c1"], "an authoritative idle snapshot clears the known old draft")
            assertEquals(false, running.first(), "the reconnect snapshot ends working even when no terminal frame arrived")
            apply("""{"kind":"text","text":{"delta":"late","turnId":"turn-two"}}""")
            assertNull(coordinator.liveTurns.value["c1"], "an old event after the idle snapshot stays fenced")
            apply("""{"kind":"text","text":{"delta":"late untagged"}}""")
            assertNull(coordinator.liveTurns.value["c1"], "untagged text cannot recreate an old turn after an idle snapshot")

            apply("""{"kind":"turn","turn":{"state":"started"}}""")
            apply("""{"kind":"text","text":{"delta":"new partial"}}""")
            assertEquals("new partial", coordinator.liveTurns.value["c1"]?.responseText)
            apply("""{"kind":"text","text":{"delta":" +tagged","turnId":"turn-four"}}""")
            assertEquals("new partial +tagged", coordinator.liveTurns.value["c1"]?.responseText, "the first tagged event binds without losing untagged partial text")
            assertEquals("turn-four", coordinator.liveTurns.value["c1"]?.turnId)
            apply("""{"kind":"turn","turn":{"state":"ended","turnId":"turn-four"}}""")
            assertEquals(false, coordinator.liveTurns.value["c1"]?.isRunning)
            assertEquals(false, running.first())

            apply("""{"kind":"turn_snapshot","turnSnapshot":{"activeTurnId":"turn-untagged"}}""")
            apply("""{"kind":"text","text":{"delta":"old partial"}}""")
            apply("""{"kind":"turn","turn":{"state":"ended"}}""")
            apply("""{"kind":"turn","turn":{"state":"started"}}""")
            apply("""{"kind":"text","text":{"delta":"new partial"}}""")
            assertEquals("new partial", coordinator.liveTurns.value["c1"]?.responseText, "a later untagged turn does not append to the completed draft")

            apply("""{"kind":"turn_snapshot","turnSnapshot":{"activeTurnId":"turn-three"}}""")
            apply("""{"kind":"text","text":{"delta":"partial"}}""")
            val reconnect = launch { coordinator.collectConversationStream("c1") }
            runCurrent()
            assertNull(running.first(), "the fresh stream has not reported its state yet")
            assertEquals("partial", coordinator.liveTurns.value["c1"]?.responseText, "reconnecting without a snapshot preserves the current draft")
            reconnect.cancelAndJoin()
            reconnectWithLegacyText = true
            coordinator.collectConversationStream("c1")
            assertEquals("partiallegacy", coordinator.liveTurns.value["c1"]?.responseText, "an old server without snapshot or turn IDs remains compatible after a newer connection")
            assertEquals("turn-three", coordinator.liveTurns.value["c1"]?.turnId)
            assertEquals(true, running.first())

            coordinator.applyConversationStreamFrame(
                "c_legacy",
                SseFrame(event = "message", data = """{"kind":"turn","turn":{"state":"started"}}"""),
            )
            coordinator.applyConversationStreamFrame(
                "c_legacy",
                SseFrame(event = "message", data = """{"kind":"text","text":{"delta":"legacy"}}"""),
            )
            assertEquals("legacy", coordinator.liveTurns.value["c_legacy"]?.responseText, "an older server without snapshots keeps the draft path compatible")
            assertEquals("turn_live", coordinator.liveTurns.value["c_legacy"]?.turnId)
            coordinator.applyConversationStreamFrame(
                "c_legacy",
                SseFrame(event = "message", data = """{"kind":"turn","turn":{"state":"ended"}}"""),
            )
            assertEquals(false, coordinator.liveTurns.value["c_legacy"]?.isRunning, "an old untagged terminal event closes its stream")
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `idle snapshot refreshes a reply committed after reconnect catch up`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-idle-snapshot-catch-up").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-idle-snapshot-catch-up", InstallationConnection.Kind.ORGANISATION, "https://snapshot-catch-up.lumenbox.example"))
            val completedReply = agentMessage("m_completed", "c1", "complete answer", 2)
            var completedAvailable = false
            var messageRequests = 0
            val transport = ApiTransport { req ->
                when {
                    req.path.startsWith("/api/v1/conversations/c1/messages") -> {
                        messageRequests += 1
                        ok(MessagePage.serializer(), MessagePage(items = if (completedAvailable) listOf(completedReply) else emptyList()))
                    }
                    req.path.startsWith("/api/v1/conversations?") -> ok(ConversationPage.serializer(), ConversationPage(items = emptyList()))
                    else -> TransportResponse(404)
                }
            }
            var streamAttempts = 0
            var messageRequestsAtSnapshot = 0
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                if (streamAttempts == 1) {
                    kotlinx.coroutines.flow.flow<SseFrame> { throw IOException("network lost during reply") }
                } else {
                    kotlinx.coroutines.flow.flow {
                        messageRequestsAtSnapshot = messageRequests
                        completedAvailable = true
                        emit(SseFrame(event = "turn_snapshot", data = """{"kind":"turn_snapshot","turnSnapshot":{}}"""))
                        awaitCancellation()
                    }
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-idle-snapshot-catch-up",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )
            coordinator.applyConversationStreamFrame(
                "c1",
                SseFrame(event = "text", data = """{"kind":"text","text":{"delta":"partial reply"}}"""),
            )

            val job = launch { coordinator.collectOrganisationConversationStreamWithRecovery("c1") }
            runCurrent()
            testScheduler.advanceTimeBy(1_000)
            runCurrent()

            assertEquals(2, streamAttempts)
            assertEquals(1, messageRequestsAtSnapshot, "the pre-connect catch-up did not yet see the completion")
            assertEquals(listOf("m_completed"), coordinator.readCachedMessages("c1").map { it.id }, "the idle snapshot triggers a durable message refresh")
            assertTrue(messageRequests > messageRequestsAtSnapshot)
            assertNull(coordinator.liveTurns.value["c1"], "the idle snapshot clears the stale partial after refreshing the reply")
            job.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a reply saved by the catch-up ends its turn after a reconnect that brings no frame`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-catch-up-ended-turn").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(connection("org-catch-up-ended-turn", InstallationConnection.Kind.ORGANISATION, "https://catch-up-ended.lumenbox.example"))
            val reply = "complete answer"
            val completedReply = agentMessage("m_completed", "c1", reply, 2)
            val finishedConversation = Conversation(id = "c1", agentId = "ag_1", agentName = "Builder", kind = "main", title = "Writer", running = false, canWrite = true)
            var completedAvailable = false
            val transport = ApiTransport { req ->
                when {
                    req.path.startsWith("/api/v1/conversations/c1/messages") ->
                        ok(MessagePage.serializer(), MessagePage(items = if (completedAvailable) listOf(completedReply) else emptyList()))
                    req.path.startsWith("/api/v1/conversations?") ->
                        ok(ConversationPage.serializer(), ConversationPage(items = listOf(finishedConversation)))
                    else -> TransportResponse(404)
                }
            }
            var streamAttempts = 0
            val connector = LiveSseConnector { _, _, _ ->
                streamAttempts += 1
                if (streamAttempts == 1) {
                    // The reply was saved whole; the connection went before the turn's last frame arrived.
                    completedAvailable = true
                    kotlinx.coroutines.flow.flow<SseFrame> { throw IOException("network lost after the last text, before the turn ended") }
                } else {
                    kotlinx.coroutines.flow.flow {
                        // Nothing is left to send: no text, no snapshot.
                        awaitCancellation()
                    }
                }
            }
            val coordinator = ConversationAndBoardCoordinator(
                connectionId = "org-catch-up-ended-turn",
                store = store,
                transportProvider = { transport },
                sseConnectorProvider = { connector },
            )
            coordinator.applyConversationStreamFrame(
                "c1",
                SseFrame(event = "text", data = """{"kind":"text","text":{"delta":"$reply"}}"""),
            )
            assertEquals(reply, coordinator.liveTurns.value["c1"]?.responseText)

            val job = launch { coordinator.collectOrganisationConversationStreamWithRecovery("c1") }
            runCurrent()
            testScheduler.advanceTimeBy(1_000)
            runCurrent()

            assertEquals(2, streamAttempts)
            assertEquals(listOf("m_completed"), coordinator.readCachedMessages("c1").map { it.id }, "the catch-up found the saved reply")
            assertNull(
                coordinator.liveTurns.value["c1"],
                "a turn the server says has ended is not left live because the catch-up trimmed what it had saved",
            )
            job.cancelAndJoin()
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
