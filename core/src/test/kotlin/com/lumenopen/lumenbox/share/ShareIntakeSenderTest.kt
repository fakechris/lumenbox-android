package com.lumenopen.lumenbox.share

import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.ConversationStartMode
import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.conversation.LEGACY_CONVERSATION_PREFIX
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.conversation.LocalUploadAttachment
import com.lumenopen.lumenbox.generated.models.MessageSent
import com.lumenopen.lumenbox.generated.models.SendMessage
import com.lumenopen.lumenbox.generated.models.Upload
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A share is put in the outbox for an agent or a conversation (`INV-2276`). The coordinators are the
 * real ones, over a transport that answers as the contract says — or, as the share sheet has it,
 * over nothing at all, when the outbox is all there is.
 */
class ShareIntakeSenderTest {
    /** [opensInTheAgentsOwn]: the installation opens a conversation in the agent's own; else elsewhere. */
    private class Host(val supportsStart: Boolean = true, val opensInTheAgentsOwn: Boolean = true) {
        val root = Files.createTempDirectory("lumenbox-share-send").toFile()
        val receipts = mutableListOf<Pair<String, Boolean>>()
        val store = InstallationStore(InMemoryKeyStoreVault(), File(root, "store")) { key, accepted ->
            receipts += key to accepted
        }
        val starts = mutableListOf<String>()
        val uploads = mutableListOf<String>()
        val messages = mutableListOf<SendMessage>()
        var refuseStart = false
        var refuseMessages = false
        val transport = ApiTransport { req ->
            val body = req.body?.toString(StandardCharsets.UTF_8)
            fun json(text: String) = TransportResponse(200, body = text.toByteArray(StandardCharsets.UTF_8))
            when {
                req.path == "/api/v1/meta" -> json(
                    """{"api":"1.27","server":"0.4.28","installation":{"mode":"organisation"},"capabilities":""" +
                        (when {
                            !supportsStart -> """["listConversations"]"""
                            opensInTheAgentsOwn -> """["listConversations","startConversation"]"""
                            else -> """["listConversations","createConversation"]"""
                        }) +
                        ""","preview":[]}""",
                )
                req.method == "GET" && req.path.startsWith("/api/v1/conversations?") -> json(
                    """{"items":[{"id":"main-for-ada","agentId":"ada","agentName":"Ada","kind":"main","title":"Ada",
                        "running":false,"canWrite":true,"updatedAt":"2026-12-09T11:00:00Z"}]}""",
                )
                req.method == "POST" && req.path == "/api/v1/conversations" -> {
                    if (refuseStart) {
                        TransportResponse(403, body = """{"code":"forbidden","error":"Not yours to open."}""".toByteArray())
                    } else {
                        val text = Json.parseToJsonElement(requireNotNull(body)).jsonObject.getValue("text").jsonPrimitive.content
                        val key = Json.parseToJsonElement(requireNotNull(body)).jsonObject.getValue("clientMessageId").jsonPrimitive.content
                        starts += text
                        json(
                            """{"conversation":{"id":"main-for-ada","agentId":"ada","agentName":"Ada","kind":"main","title":"Ada",
                                "running":false,"canWrite":true},"sent":{"messageId":"sent-first","clientMessageId":"$key",
                                "conversationId":"main-for-ada","acceptedAt":"2026-12-09T12:00:05Z"}}""",
                        )
                    }
                }
                req.method == "POST" && req.path.startsWith("/api/v1/uploads?") -> {
                    uploads += req.path
                    json(
                        LumenBoxJson.default.encodeToString(
                            Upload.serializer(),
                            Upload(
                                id = "att_${uploads.size - 1}",
                                conversationId = "",
                                name = req.path.substringAfter("name="),
                                mimeType = "application/pdf",
                                kind = "file",
                                sizeBytes = req.body?.size?.toLong() ?: 0L,
                                expiresAt = OffsetDateTime.parse("2027-01-01T00:00:00Z"),
                            ),
                        ),
                    )
                }
                req.method == "POST" && req.path.endsWith("/messages") -> {
                    if (refuseMessages) {
                        TransportResponse(403, body = """{"code":"forbidden","error":"Not yours to write in."}""".toByteArray())
                    } else {
                    val sent = LumenBoxJson.default.decodeFromString(SendMessage.serializer(), requireNotNull(body))
                    messages += sent
                    json(
                        LumenBoxJson.default.encodeToString(
                            MessageSent.serializer(),
                            MessageSent(
                                messageId = "m_${messages.size}",
                                clientMessageId = sent.clientMessageId,
                                conversationId = req.path.removePrefix("/api/v1/conversations/").removeSuffix("/messages"),
                                acceptedAt = OffsetDateTime.parse("2026-12-09T12:00:06Z"),
                            ),
                        ),
                    )
                    }
                }
                else -> TransportResponse(404, body = """{"code":"api-not-found","error":"no such thing"}""".toByteArray())
            }
        }

        init {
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
    }

    /** The two coordinators a share needs — answering, or with nothing behind them, as the share sheet has them. */
    private class Coordinators(host: Host, online: Boolean) {
        val transport = if (online) host.transport else null
        val chat = ConversationAndBoardCoordinator("org-a", host.store, { transport })
        val light = LightManagementCoordinator("org-a", host.store, { transport })
        val sender = ShareIntakeSender(chat, light, isOrganisation = true)
    }

    private val roots = mutableListOf<File>()

    private fun host(supportsStart: Boolean = true, opensInTheAgentsOwn: Boolean = true) = Host(supportsStart, opensInTheAgentsOwn).also { roots += it.root }

    private fun file(name: String, size: Int = 4) =
        LocalUploadAttachment(localId = "loc_$name", fileName = name, mimeType = "application/pdf", bytes = ByteArray(size) { 1 })

    private fun problemOf(block: suspend () -> Unit): ShareSendProblem =
        assertThrows(ShareSendException::class.java) { runBlocking { block() } }.problem

    /** Sent as the sheet sends it once the person was told who reads where it goes. */
    private suspend fun ShareIntakeSender.told(
        target: ShareTarget,
        text: String,
        attachments: List<LocalUploadAttachment> = emptyList(),
        blankText: String = "",
    ): ShareSendOutcome = send(target, text, saidOthersRead = true, attachments = attachments, blankText = blankText)

    @Test
    fun `only a host receipt resolves the staged share, including the last file after opening`() = runTest {
        for (target in listOf(ShareTarget.Conversation("main-for-ada"), ShareTarget.Agent("ada", "Ada"))) {
            for (files in listOf(emptyList(), listOf(file("test.pdf")))) {
                val host = host()
                val online = Coordinators(host, online = true)
                online.light.refreshConversationCreationSupport()
                val offline = Coordinators(host, online = false)
                val staged = mutableListOf<String>()
                val sender = ShareIntakeSender(offline.chat, offline.light, true) { staged += it }
                sender.told(target, "hello", files)
                assertTrue(host.receipts.isEmpty())
                val key = staged.last()
                online.light.flushPendingConversationCreations()
                if (files.isNotEmpty()) assertTrue(host.receipts.none { it.first == key })
                online.chat.flushPendingConversationsQueue()
                online.chat.flushPendingConversationsQueue()
                assertEquals(listOf(key to true), host.receipts.filter { it.first == key })
            }
        }
    }

    @Test
    fun `a place that became one others can read after the sheet was made has nothing staged for it on the word that was given`() = runTest {
        val host = host()
        // The sheet was made from what this phone had then: the agent, no conversation of its own,
        // and nothing heard of how the installation opens one. Nothing was said of other members.
        val sheet = Coordinators(host, online = false)
        assertFalse(sheet.chat.readCachedConversations().any { it.kind == "main" })
        assertEquals(ConversationStartMode.UNAVAILABLE, sheet.light.conversationStartMode())
        // While the sheet is up, the app — or the outbox's worker — reads the installation again and
        // caches Ada's main conversation.
        Coordinators(host, online = true).chat.refreshConversations()

        assertEquals(
            ShareSendProblem.OTHERS_CAN_READ_NOW,
            problemOf { sheet.sender.send(ShareTarget.Agent("ada", "Ada"), "Look at this", saidOthersRead = false, attachments = listOf(file("report.pdf"))) },
        )
        assertEquals(0, sheet.chat.pendingPromptCount(), "no record of a message waits")
        assertTrue(sheet.chat.readCachedMessages("main-for-ada").none { it.pendingSend }, "not in the conversation it would have gone to")
        assertEquals(0, sheet.light.pendingCreateConversationCount(), "and no conversation was opened")
        assertTrue(host.store.openOfflineStore("org-a").rowKeys("stagedUploadBlobs").isEmpty(), "nor do its files")

        // The sheet looks again and says it; the person sends again. Now it goes there.
        val again = sheet.sender.send(ShareTarget.Agent("ada", "Ada"), "Look at this", saidOthersRead = true, attachments = listOf(file("report.pdf")))
        assertEquals(ShareSendOutcome("main-for-ada", ShareSendState.WAITING_FOR_CONNECTION), again)
        assertEquals(1, sheet.chat.pendingPromptCount())
    }

    @Test
    fun `a share that would open the agent's own conversation now, unword, has nothing staged for it`() = runTest {
        val host = host()
        val sheet = Coordinators(host, online = false)
        // While the sheet is up, the phone hears that the installation opens a conversation in the
        // agent's own.
        Coordinators(host, online = true).light.refreshConversationCreationSupport()
        assertEquals(ConversationStartMode.SEND_TO_AGENT, sheet.light.conversationStartMode())

        assertEquals(ShareSendProblem.OTHERS_CAN_READ_NOW, problemOf { sheet.sender.send(ShareTarget.Agent("ada", "Ada"), "Hello", saidOthersRead = false) })
        assertEquals(0, sheet.chat.pendingPromptCount(), "no message waits")
        assertEquals(0, sheet.light.pendingCreateConversationCount(), "and no opening")
    }

    @Test
    fun `an opening refused for the word takes its files back`() = runTest {
        val host = host()
        Coordinators(host, online = true).light.refreshConversationCreationSupport()
        val sheet = Coordinators(host, online = false)
        // The files go under the conversation's local name before the opening is asked for, and are
        // taken back when it is refused: nothing waits for an opening that is not made.
        assertEquals(
            ShareSendProblem.OTHERS_CAN_READ_NOW,
            problemOf { sheet.sender.send(ShareTarget.Agent("ada", "Ada"), "", saidOthersRead = false, attachments = listOf(file("report.pdf")), blankText = "A report") },
        )
        assertTrue(host.store.openOfflineStore("org-a").rowKeys("stagedUploadBlobs").isEmpty(), "its files do not wait")
        assertEquals(0, sheet.chat.pendingPromptCount(), "nor a message under the conversation's local name")
        assertEquals(0, sheet.light.pendingCreateConversationCount(), "nor the opening")
    }

    @Test
    fun `an opening that would not go to the agent's own conversation is made unword`() = runTest {
        // An installation that opens a conversation elsewhere than in the agent's own: whoever
        // reads it there, it is not the other members with access to the agent.
        val host = host(opensInTheAgentsOwn = false)
        Coordinators(host, online = true).light.refreshConversationCreationSupport()
        val sheet = Coordinators(host, online = false)
        assertEquals(ConversationStartMode.CREATE, sheet.light.conversationStartMode())

        val made = sheet.sender.send(ShareTarget.Agent("ada", "Ada"), "Hello", saidOthersRead = false, attachments = listOf(file("report.pdf")))

        assertEquals(ShareSendState.WAITING_FOR_CONNECTION, made.state, "nothing answers here, so it waits — and nothing was refused for the word")
        assertEquals(1, sheet.light.pendingCreateConversationCount(), "the opening is made")
        assertEquals(1, sheet.chat.pendingPromptCount(), "and its files wait behind it")
    }

    @Test
    fun `to an agent of a personal Mac an opening is made unword, wherever the installation opens it`() = runTest {
        // On a personal Mac there is nobody else to read it. The word is not required, though this
        // phone heard that the installation opens the conversation in the agent's own.
        val host = host()
        Coordinators(host, online = true).light.refreshConversationCreationSupport()
        val sheet = Coordinators(host, online = false)
        assertEquals(ConversationStartMode.SEND_TO_AGENT, sheet.light.conversationStartMode())

        val made = ShareIntakeSender(sheet.chat, sheet.light, isOrganisation = false)
            .send(ShareTarget.Agent("ada", "Ada"), "Hello", saidOthersRead = false, attachments = listOf(file("report.pdf")))

        assertEquals(ShareSendState.WAITING_FOR_CONNECTION, made.state, "nothing answers here, so it waits — and nothing was refused for the word")
        assertEquals(1, sheet.light.pendingCreateConversationCount(), "the opening is made")
    }

    @Test
    fun `the word refuses a share only where others would read it`() = runTest {
        val host = host()
        // An organisation's agent with no conversation of its own, on a phone that has not heard
        // that the installation opens one in its place: nobody else would read it.
        val sheet = Coordinators(host, online = false)
        assertEquals(ConversationStartMode.UNAVAILABLE, sheet.light.conversationStartMode())
        assertFalse(sheet.chat.readCachedConversations().any { it.kind == "main" })

        // The opening is what this phone cannot do — that is what refuses the share, not the word.
        assertEquals(
            ShareSendProblem.CANNOT_START_CONVERSATION,
            problemOf { sheet.sender.send(ShareTarget.Agent("ada", "Ada"), "Hello", saidOthersRead = false) },
        )
    }

    @Test
    fun `the word is held to what the installation is, and to the place`() = runTest {
        val host = host()
        Coordinators(host, online = true).chat.refreshConversations()
        val quiet = Coordinators(host, online = false)
        // On a personal Mac there is nobody else to read it, whatever was said.
        assertEquals(
            ShareSendOutcome("main-for-ada", ShareSendState.WAITING_FOR_CONNECTION),
            ShareIntakeSender(quiet.chat, quiet.light, isOrganisation = false).send(ShareTarget.Agent("ada", "Ada"), "Hello", saidOthersRead = false),
        )
        // A conversation picked is where it was said to go, whoever reads it.
        assertEquals(
            ShareSendOutcome("main-for-ada", ShareSendState.WAITING_FOR_CONNECTION),
            quiet.sender.send(ShareTarget.Conversation("main-for-ada"), "Hello again", saidOthersRead = false),
        )
    }

    @Test
    fun `a message past what one message may hold is not staged, for the installation to refuse`() = runTest {
        val host = host()
        val quiet = Coordinators(host, online = false)
        // The contract's `SendMessage.text`: at most 20,000 characters. Queued all the same, it
        // would be refused when the outbox came to it, and would stop the queue behind it.
        val failed = runCatching { quiet.sender.told(ShareTarget.Conversation("conv_1"), "x".repeat(20_001)) }.exceptionOrNull()

        assertNotNull(failed, "too long to go as it is")
        assertEquals(0, quiet.chat.pendingPromptCount(), "nothing waits")
        assertTrue(quiet.chat.readCachedMessages("conv_1").none { it.pendingSend }, "and no line of it is in the conversation")

        // The last character within it goes.
        quiet.sender.told(ShareTarget.Conversation("conv_1"), "x".repeat(20_000))
        assertEquals(1, quiet.chat.pendingPromptCount())

        // The opening words of a conversation that is not there yet are a message too: refused
        // before anything is staged under the conversation's local name.
        assertEquals(
            ShareSendProblem.TOO_LONG,
            problemOf { quiet.sender.told(ShareTarget.Agent("ada", "Ada"), "", listOf(file("report.pdf")), blankText = "y".repeat(20_001)) },
        )
        assertTrue(host.store.openOfflineStore("org-a").rowKeys("stagedUploadBlobs").isEmpty(), "and its files do not wait for an opening that is not made")
    }

    @Test
    fun `a conversation the phone has learned it may not write in is not written in`() = runTest {
        val host = host()
        // The directory said so while the sheet was up: the sheet still holds the conversation picked.
        val asTheDirectorySays = ApiTransport { req ->
            TransportResponse(
                200,
                body = """{"items":[{"id":"conv_read_only","agentId":"ada","agentName":"Ada","kind":"other","title":"Read only",
                    "running":false,"canWrite":false,"updatedAt":"2026-12-09T11:00:00Z"}]}""".toByteArray(StandardCharsets.UTF_8),
            )
        }
        ConversationAndBoardCoordinator("org-a", host.store, { asTheDirectorySays }).refreshConversations()
        val quiet = Coordinators(host, online = false)

        val failed = runCatching { quiet.sender.told(ShareTarget.Conversation("conv_read_only"), "Look at this") }.exceptionOrNull()

        assertNotNull(failed, "not put into a conversation this credential may not write in")
        assertEquals(0, quiet.chat.pendingPromptCount(), "nothing waits for the installation to refuse it")

        // One this phone may write in, and one it has not heard of, go on as before.
        quiet.sender.told(ShareTarget.Conversation("conv_1"), "Look at this")
        assertEquals(1, quiet.chat.pendingPromptCount())
    }

    @Test
    fun `an opening whose record the phone will not take leaves no files waiting`() = runTest {
        val host = host()
        Coordinators(host, online = true).light.refreshConversationCreationSupport()
        val quiet = Coordinators(host, online = false)
        // The record of the opening is the one thing the phone refuses to write.
        val inTheWay = File(host.root, "store/org-a/pendingCreateConversations.bin.tmp")
        assertTrue(inTheWay.mkdirs(), "this test needs the offline store's directory to be there")

        val failed = runCatching { quiet.sender.told(ShareTarget.Agent("ada", "Ada"), "Hello", listOf(file("report.pdf"))) }.exceptionOrNull()

        assertNotNull(failed, "the opening did not go through")
        assertTrue(host.store.openOfflineStore("org-a").rowKeys("stagedUploadBlobs").isEmpty(), "and its files do not wait for an opening that never was")
        assertEquals(0, quiet.chat.pendingPromptCount(), "nor a message under the conversation's local name")
        assertEquals(0, quiet.light.pendingCreateConversationCount(), "nor the opening itself, where the phone would not save it")
        assertTrue(inTheWay.delete())
    }

    @AfterEach
    fun removeRoots() {
        roots.forEach { it.deleteRecursively() }
    }

    @Test
    fun `to a conversation, the text and the files go as one message`() = runTest {
        val host = host()
        val c = Coordinators(host, online = true)

        val outcome = c.sender.told(ShareTarget.Conversation("conv_1"), "Look at this", listOf(file("report.pdf")))

        assertEquals(ShareSendOutcome("conv_1", ShareSendState.SENT), outcome)
        assertEquals(1, host.uploads.size)
        assertEquals(listOf("Look at this"), host.messages.map { it.text })
        assertEquals(listOf(listOf("att_0")), host.messages.map { it.attachmentIds })
    }

    @Test
    fun `to an agent with a conversation of its own, it goes into that conversation, also when nothing answers`() = runTest {
        val host = host()
        Coordinators(host, online = true).let { it.light.refreshConversationCreationSupport(); it.chat.refreshConversations() }

        val quiet = Coordinators(host, online = false)
        val outcome = quiet.sender.told(ShareTarget.Agent("ada", "Ada"), "Look at this", listOf(file("report.pdf")))

        assertEquals(ShareSendOutcome("main-for-ada", ShareSendState.WAITING_FOR_CONNECTION), outcome)
        assertTrue(quiet.light.undeliveredConversations().isEmpty(), "no conversation is opened: the agent has one")
        val waiting = quiet.chat.readCachedMessages("main-for-ada").single { it.pendingSend }
        assertEquals(1, waiting.attachments.size, "text and files in one message")
        assertTrue(host.starts.isEmpty(), "and nothing was sent: nothing answered")
    }

    @Test
    fun `to an agent without a conversation, nothing answering, the opening words wait and the files wait behind them`() = runTest {
        val host = host()
        // What the installation takes was learned while it answered — the share sheet itself never asks.
        Coordinators(host, online = true).light.refreshConversationCreationSupport()
        val quiet = Coordinators(host, online = false)

        val outcome = quiet.sender.told(ShareTarget.Agent("ada", "Ada"), "", listOf(file("report.pdf")), blankText = "1 file")

        assertTrue(outcome.conversationId.startsWith("local_conv_"), "the conversation has only its local name so far")
        assertEquals(ShareSendState.WAITING_FOR_CONNECTION, outcome.state)
        assertEquals(1, quiet.light.undeliveredConversations().size)
        val behind = quiet.chat.readCachedMessages(outcome.conversationId).single()
        assertEquals(1, behind.attachments.size)
        assertTrue(behind.pendingSend)

        // The installation answers again: the worker's order — the openings first, then the queue.
        val back = Coordinators(host, online = true)
        back.light.refreshConversationCreationSupport()
        val opened = back.light.flushPendingConversationCreations().single()
        assertEquals("main-for-ada", opened.id)
        assertEquals(1, back.chat.flushPendingConversationsQueue())
        assertEquals(listOf("1 file"), host.starts, "the blank text opened the conversation")
        assertEquals(1, host.uploads.size)
        assertEquals(listOf(""), host.messages.map { it.text }, "the files follow as a message of their own")
        assertEquals(listOf(listOf("att_0")), host.messages.map { it.attachmentIds })
        assertTrue(back.chat.readCachedMessages("main-for-ada").none { it.pendingSend }, "nothing is left waiting")
    }

    @Test
    fun `to an agent without a conversation, answered, the words open it and the files follow`() = runTest {
        val host = host()
        val c = Coordinators(host, online = true)
        c.light.refreshConversationCreationSupport()

        val outcome = c.sender.told(ShareTarget.Agent("ada", "Ada"), "Summarise this", listOf(file("report.pdf")))

        assertEquals(ShareSendOutcome("main-for-ada", ShareSendState.SENT), outcome)
        assertEquals(listOf("Summarise this"), host.starts)
        assertEquals(1, host.uploads.size)
        assertEquals(listOf(""), host.messages.map { it.text })
        assertEquals(listOf(listOf("att_0")), host.messages.map { it.attachmentIds })
    }

    @Test
    fun `words alone to a new agent are one message, and nothing at all is refused`() = runTest {
        val host = host()
        Coordinators(host, online = true).light.refreshConversationCreationSupport()
        val quiet = Coordinators(host, online = false)

        val outcome = quiet.sender.told(ShareTarget.Agent("ada", "Ada"), "Hello")

        assertEquals(ShareSendState.WAITING_FOR_CONNECTION, outcome.state)
        assertTrue(quiet.chat.readCachedMessages(outcome.conversationId).isEmpty(), "nothing follows the words")
        assertEquals(ShareSendProblem.NOTHING_TO_SHARE, problemOf { quiet.sender.told(ShareTarget.Conversation("conv_1"), "  ") })
        assertEquals(ShareSendProblem.NOTHING_TO_SHARE, problemOf { quiet.sender.told(ShareTarget.Agent("ada"), "  ") })
        assertEquals(ShareSendProblem.AGENT_REQUIRED, problemOf { quiet.sender.told(ShareTarget.Agent(" "), "Hello") })
    }

    @Test
    fun `what the installation will not take is said by its kind`() = runTest {
        val host = host()
        val c = Coordinators(host, online = true)
        c.light.refreshConversationCreationSupport()
        host.refuseStart = true
        assertEquals(ShareSendProblem.REFUSED, problemOf { c.sender.told(ShareTarget.Agent("ada"), "Hello") })
        // Into a conversation that is there, a share is put in the outbox whatever comes: the
        // installation's refusal, when it answers, is the message's own state in the conversation.
        host.refuseMessages = true
        assertEquals(
            ShareSendOutcome("conv_1", ShareSendState.WAITING_FOR_CONNECTION),
            c.sender.told(ShareTarget.Conversation("conv_1"), "Hello"),
        )
        assertTrue(c.chat.readCachedMessages("conv_1").single().pendingSend)

        val plain = host(supportsStart = false)
        Coordinators(plain, online = true).light.refreshConversationCreationSupport()
        assertEquals(
            ShareSendProblem.CANNOT_START_CONVERSATION,
            problemOf { Coordinators(plain, online = false).sender.told(ShareTarget.Agent("ada"), "Hello") },
        )
        assertTrue(plain.starts.isEmpty())
    }

    @Test
    fun `an opening that went through, with files the installation will not take, waits and is said to`() = runTest {
        val host = host()
        val c = Coordinators(host, online = true)
        c.light.refreshConversationCreationSupport()
        host.refuseMessages = true

        val outcome = c.sender.told(ShareTarget.Agent("ada", "Ada"), "Summarise this", listOf(file("report.pdf")))

        assertEquals("main-for-ada", outcome.conversationId)
        assertEquals(ShareSendState.WAITING_FOR_CONNECTION, outcome.state, "the files did not go: that is what is said")
        assertEquals(listOf("Summarise this"), host.starts, "the opening went")
        assertEquals(1, host.uploads.size)
        assertTrue(c.chat.readCachedMessages("main-for-ada").single { it.pendingSend }.attachments.isNotEmpty(), "the files wait in the conversation")
    }

    @Test
    fun `the outbox opens the conversation while the share is still putting its files in, and the files still follow`() = runTest {
        val host = host()
        Coordinators(host, online = true).light.refreshConversationCreationSupport()
        // The outbox worker has coordinators of its own, as OutboundSyncWorker makes them: nothing is
        // shared with the share's.
        val worker = Coordinators(host, online = true)
        val ranInBetween = AtomicBoolean(false)
        // What came of the first worker's run is kept, and not only joined: a join says that it ended,
        // not how.
        val firstWorker = AtomicReference<Result<List<ConversationSummary>>?>(null)
        val share = ShareIntakeSender(
            isOrganisation = true,
            conversations = ConversationAndBoardCoordinator("org-a", host.store, { null }),
            lightManagement = LightManagementCoordinator("org-a", host.store, {
                // The worker runs while the share is busy with its opening: it opens the conversation
                // and moves whatever waits under its local name.
                if (!ranInBetween.getAndSet(true)) {
                    thread(name = "lumenbox-outbox-worker") {
                        firstWorker.set(runCatching { runBlocking { worker.light.flushPendingConversationCreations() } })
                    }.join()
                }
                null
            }),
        )

        share.told(ShareTarget.Agent("ada", "Ada"), "", listOf(file("report.pdf")), blankText = "1 file")

        assertTrue(ranInBetween.get(), "the worker did run in between")
        // The first worker opened the conversation itself. Had it failed after its request, the second
        // flush below could have finished the opening, and nothing would have said so.
        assertEquals("main-for-ada", requireNotNull(firstWorker.get()).getOrThrow().single().id, "the opening went")
        assertEquals(listOf("1 file"), host.starts, "and once")
        // The worker's order again: the openings first, then the queue.
        worker.light.flushPendingConversationCreations()
        worker.chat.flushPendingConversationsQueue()
        assertEquals(1, host.uploads.size, "the files follow the opening, whoever opened the conversation")
        assertEquals(listOf(listOf("att_0")), host.messages.map { it.attachmentIds })
        assertTrue(worker.chat.readCachedMessages("main-for-ada").none { it.pendingSend }, "nothing is left waiting")
    }

    @Test
    fun `files this phone could not put away leave no opening behind`() = runTest {
        val host = host()
        Coordinators(host, online = true).light.refreshConversationCreationSupport()
        // The storage refuses as the files are put away — here before a byte of them is written.
        val refusing = ConversationAndBoardCoordinator("org-a", host.store, { null }, clock = { error("no space left on this phone") })
        val quiet = Coordinators(host, online = false)
        val share = ShareIntakeSender(refusing, quiet.light, isOrganisation = true)

        assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking { share.told(ShareTarget.Agent("ada", "Ada"), "", listOf(file("report.pdf")), blankText = "1 file") }
        }

        assertTrue(quiet.light.undeliveredConversations().isEmpty(), "an opening with nothing behind it is not left to be carried")
        assertEquals(0, refusing.pendingPromptCount(), "and nothing waits under a name that will not be a conversation")

        // A second try is then the first: one opening, with its files behind it.
        val again = quiet.sender.told(ShareTarget.Agent("ada", "Ada"), "", listOf(file("report.pdf")), blankText = "1 file")
        assertEquals(1, quiet.light.undeliveredConversations().size)
        assertEquals(1, quiet.chat.readCachedMessages(again.conversationId).size)
    }

    @Test
    fun `files whose message could not be written among its conversation's are taken back, and a second try is the first`() = runTest {
        val host = host()
        val quiet = Coordinators(host, online = false)
        val offline = host.store.openOfflineStore("org-a")
        // The files go in, and the message waiting for them; writing that message among the
        // conversation's own is what fails — as it does when the phone has no room left at that point.
        offline.putText("conversationMessages", "conv_1", "not a list of messages")

        assertThrows(SerializationException::class.java) {
            runBlocking { quiet.chat.sendMessageWithAttachments("conv_1", "Look at this", listOf(file("one.pdf"), file("two.pdf"))) }
        }

        assertEquals(0, quiet.chat.pendingPromptCount(), "no message is left waiting")
        assertTrue(offline.rowKeys("stagedUploadBlobs").isEmpty(), "and no file is left staged")

        // Room is made, and the person tries again: that try is the first.
        offline.deleteRow("conversationMessages", "conv_1")
        quiet.sender.told(ShareTarget.Conversation("conv_1"), "Look at this", listOf(file("one.pdf")))
        assertEquals(1, quiet.chat.pendingPromptCount(), "one message waits, not the failed one beside it")
        assertEquals(listOf("one.pdf"), quiet.chat.readCachedMessages("conv_1").single().attachments.map { it.name })
    }

    @Test
    fun `an opening the installation will not take takes its files back`() = runTest {
        val host = host()
        val answered = Coordinators(host, online = true)
        answered.light.refreshConversationCreationSupport()
        host.refuseStart = true

        assertEquals(ShareSendProblem.REFUSED, problemOf { answered.sender.told(ShareTarget.Agent("ada", "Ada"), "Summarise this", listOf(file("report.pdf"))) })

        assertEquals(0, answered.chat.pendingPromptCount(), "nothing waits for a conversation that will not be opened")
        assertTrue(host.uploads.isEmpty(), "and nothing of the files was sent")

        // An installation that does not open conversations at all.
        val plain = host(supportsStart = false)
        Coordinators(plain, online = true).light.refreshConversationCreationSupport()
        val quiet = Coordinators(plain, online = false)
        assertEquals(
            ShareSendProblem.CANNOT_START_CONVERSATION,
            problemOf { quiet.sender.told(ShareTarget.Agent("ada", "Ada"), "Hello", listOf(file("report.pdf"))) },
        )
        assertEquals(0, quiet.chat.pendingPromptCount(), "nothing waits for a conversation that cannot be opened")
    }

    @Test
    fun `files put under a conversation's local name do not wait for the outbox`() = runTest {
        val host = host()
        val c = Coordinators(host, online = false)
        // The outbox's worker holds the queue's lock, as it does while it carries what waits there.
        val outbox = host.store.openOfflineStore("org-a")
        outbox.conversationOutboxMutex.lock()
        try {
            val putting = launch { c.chat.sendMessageWithAttachments("local_conv_cconv_soon", "", listOf(file("report.pdf"))) }
            runCurrent()

            assertTrue(putting.isCompleted, "nothing waited for the outbox: what waits under a local name is not the queue's to send")
            assertEquals(1, c.chat.pendingPromptCount())
        } finally {
            outbox.conversationOutboxMutex.unlock()
        }
    }

    @Test
    fun `a share whose sheet goes away while its opening waits its turn is left whole in the outbox, not half`() = runTest {
        val host = host()
        Coordinators(host, online = true).light.refreshConversationCreationSupport()
        // An opening is being replayed on this coordinator and answers slowly: it holds the
        // coordinator's turn for as long as it is not answered.
        val answering = AtomicBoolean(false)
        val answer = CompletableDeferred<Unit>()
        val slow = ApiTransport { req -> answer.await(); host.transport.send(req) }
        val light = LightManagementCoordinator("org-a", host.store, { if (answering.get()) slow else null })
        val chat = ConversationAndBoardCoordinator("org-a", host.store, { null })
        runCatching { light.createConversation(primaryAgentId = "linus", primaryAgentName = "Linus", initialText = "Hello") }
        answering.set(true)
        val replay = launch { light.retryUndeliveredConversation(light.undeliveredConversations().single().key) }
        runCurrent()

        val sending = launch { ShareIntakeSender(chat, light, isOrganisation = true).told(ShareTarget.Agent("ada", "Ada"), "", listOf(file("report.pdf")), blankText = "1 file") }
        answering.set(false)
        runCurrent()
        assertEquals(1, chat.pendingPromptCount(), "the files are in under the local name; the opening waits for its turn")

        // The sheet goes away now — the phone was turned, the sheet dismissed.
        sending.cancel()
        runCurrent()
        answer.complete(Unit)
        joinAll(replay, sending)
        runCurrent()

        val waiting = light.undeliveredConversations()
        assertEquals(1, waiting.size, "what waits under a local name has an opening to carry it")
        assertEquals(1, chat.readCachedMessages("${LEGACY_CONVERSATION_PREFIX}${waiting.single().key}").sumOf { it.attachments.size }, "behind its own opening")
    }
}
