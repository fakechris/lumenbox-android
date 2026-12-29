package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.contract.ApprovalGrantScope
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.StepUpProof
import com.lumenopen.lumenbox.contract.VendoredContract
import com.lumenopen.lumenbox.contract.WakeNotification
import com.lumenopen.lumenbox.conversation.ConversationStreamEffect
import com.lumenopen.lumenbox.conversation.WorkStateKind
import com.lumenopen.lumenbox.conversation.isoInstant
import com.lumenopen.lumenbox.conversation.messageRoleFor
import com.lumenopen.lumenbox.conversation.toDomain
import com.lumenopen.lumenbox.generated.models.Agent
import com.lumenopen.lumenbox.generated.models.AgentPage
import com.lumenopen.lumenbox.generated.models.ApprovalDecision
import com.lumenopen.lumenbox.generated.models.AuthProviderList
import com.lumenopen.lumenbox.generated.models.InboxAnswer
import com.lumenopen.lumenbox.generated.models.AgentPauseAck
import com.lumenopen.lumenbox.generated.models.Attachment
import com.lumenopen.lumenbox.generated.models.BoxList
import com.lumenopen.lumenbox.generated.models.Conversation
import com.lumenopen.lumenbox.generated.models.ConversationStarted
import com.lumenopen.lumenbox.generated.models.EventPage
import com.lumenopen.lumenbox.generated.models.Fork
import com.lumenopen.lumenbox.generated.models.ForkCancelled
import com.lumenopen.lumenbox.generated.models.ForkList
import com.lumenopen.lumenbox.generated.models.InboxAllowResult
import com.lumenopen.lumenbox.generated.models.InboxReceipt
import com.lumenopen.lumenbox.generated.models.InboxReceiptPage
import com.lumenopen.lumenbox.generated.models.InboxReply
import com.lumenopen.lumenbox.generated.models.InboxReplyAck
import com.lumenopen.lumenbox.generated.models.LedgerEvent
import com.lumenopen.lumenbox.generated.models.PushDiagnostics
import com.lumenopen.lumenbox.generated.models.PushDispatch
import com.lumenopen.lumenbox.generated.models.Routine
import com.lumenopen.lumenbox.generated.models.RoutinePage
import com.lumenopen.lumenbox.generated.models.RoutineRunPage
import com.lumenopen.lumenbox.generated.models.SkillPage
import com.lumenopen.lumenbox.generated.models.TemplatePage
import com.lumenopen.lumenbox.generated.models.InboxReplyDecision
import com.lumenopen.lumenbox.generated.models.Board
import com.lumenopen.lumenbox.generated.models.CardAction
import com.lumenopen.lumenbox.generated.models.Changes
import com.lumenopen.lumenbox.generated.models.ConversationEvent
import com.lumenopen.lumenbox.generated.models.ConversationPage
import com.lumenopen.lumenbox.generated.models.DecisionAck
import com.lumenopen.lumenbox.generated.models.Deliverable
import com.lumenopen.lumenbox.generated.models.DevicePairing
import com.lumenopen.lumenbox.generated.models.DevicePush
import com.lumenopen.lumenbox.generated.models.DevicePushRemoved
import com.lumenopen.lumenbox.generated.models.DevicePushRequest
import com.lumenopen.lumenbox.generated.models.DeviceSignIn
import com.lumenopen.lumenbox.generated.models.DeviceTokens
import com.lumenopen.lumenbox.generated.models.DesktopClipboardResult
import com.lumenopen.lumenbox.generated.models.DesktopTicket
import com.lumenopen.lumenbox.generated.models.DesktopTicketRequest
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.generated.models.Me
import com.lumenopen.lumenbox.generated.models.MessagePage
import com.lumenopen.lumenbox.generated.models.MessageSent
import com.lumenopen.lumenbox.generated.models.MessageExport
import com.lumenopen.lumenbox.generated.models.StartSidechat
import com.lumenopen.lumenbox.generated.models.Meta
import com.lumenopen.lumenbox.generated.models.Notification
import com.lumenopen.lumenbox.generated.models.OAuthExchange
import com.lumenopen.lumenbox.generated.models.OAuthStart
import com.lumenopen.lumenbox.generated.models.OAuthStarted
import com.lumenopen.lumenbox.generated.models.DeviceEnded
import com.lumenopen.lumenbox.generated.models.SendMessage
import com.lumenopen.lumenbox.generated.models.SendNow
import com.lumenopen.lumenbox.generated.models.TokenRefresh
import com.lumenopen.lumenbox.generated.models.TurnStop
import com.lumenopen.lumenbox.generated.models.Upload
import com.lumenopen.lumenbox.generated.models.Work
import com.lumenopen.lumenbox.generated.models.WorkChangePage
import com.lumenopen.lumenbox.generated.models.WorkDecision
import com.lumenopen.lumenbox.generated.models.WorkPage
import com.lumenopen.lumenbox.generated.models.Error as ApiError
import com.lumenopen.lumenbox.conversation.SseFrame
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import java.time.OffsetDateTime

/**
 * The vendored contract package (`contracts/lumenbox-contract`, docs/110 §6.1), held to what it says
 * about itself: every file is what the manifest's digest says, the version is the one pinned, every
 * answer, refusal and live event decodes with the models made from its document — and each as a newer
 * server sends it — and what the app sends carries only what the document names.
 */
class ContractPackageTest {
    private val json = LumenBoxJson.default
    private val packageDir: File = System.getProperty("lumenbox.contract.dir")
        ?.let { File(it) }
        ?: File("build").resolve("../../contracts/${VendoredContract.PACKAGE_NAME}").canonicalFile

    private fun read(path: String): String = File(packageDir, path).readText()
    private val manifest: JsonObject by lazy { json.parseToJsonElement(read("manifest.json")).jsonObject }
    private fun entries(role: String): List<JsonObject> = manifest["files"]!!.jsonArray
        .map { it.jsonObject }
        .filter { it["role"]?.jsonPrimitive?.content == role }

    /** What the manifest says each example is. A schema this table does not know fails: it is added here when the package gains one. */
    private val schemas: Map<String, KSerializer<*>> = mapOf(
        "AgentPauseAck" to AgentPauseAck.serializer(),
        "Attachment" to Attachment.serializer(),
        "BoxList" to BoxList.serializer(),
        "Conversation" to Conversation.serializer(),
        "ConversationStarted" to ConversationStarted.serializer(),
        "EventPage" to EventPage.serializer(),
        "Fork" to Fork.serializer(),
        "ForkCancelled" to ForkCancelled.serializer(),
        "ForkList" to ForkList.serializer(),
        "InboxAllowResult" to InboxAllowResult.serializer(),
        "InboxReceipt" to InboxReceipt.serializer(),
        "InboxReceiptPage" to InboxReceiptPage.serializer(),
        "InboxReply" to InboxReply.serializer(),
        "InboxReplyAck" to InboxReplyAck.serializer(),
        "LedgerEvent" to LedgerEvent.serializer(),
        "PushDiagnostics" to PushDiagnostics.serializer(),
        "PushDispatch" to PushDispatch.serializer(),
        "Routine" to Routine.serializer(),
        "RoutinePage" to RoutinePage.serializer(),
        "RoutineRunPage" to RoutineRunPage.serializer(),
        "SkillPage" to SkillPage.serializer(),
        "TemplatePage" to TemplatePage.serializer(),
        "Agent" to Agent.serializer(),
        "AgentPage" to AgentPage.serializer(),
        "AuthProviderList" to AuthProviderList.serializer(),
        "Board" to Board.serializer(),
        "Changes" to Changes.serializer(),
        "ConversationEvent" to ConversationEvent.serializer(),
        "ConversationPage" to ConversationPage.serializer(),
        "DecisionAck" to DecisionAck.serializer(),
        "Deliverable" to Deliverable.serializer(),
        "DesktopClipboardResult" to DesktopClipboardResult.serializer(),
        "DesktopTicket" to DesktopTicket.serializer(),
        "SendNow" to SendNow.serializer(),
        "DeviceEnded" to DeviceEnded.serializer(),
        "DevicePage" to com.lumenopen.lumenbox.generated.models.DevicePage.serializer(),
        "DevicePush" to DevicePush.serializer(),
        "DevicePushRemoved" to DevicePushRemoved.serializer(),
        "DeviceSignIn" to DeviceSignIn.serializer(),
        "DeviceTokens" to DeviceTokens.serializer(),
        "InboxPage" to InboxPage.serializer(),
        "Me" to Me.serializer(),
        "MessagePage" to MessagePage.serializer(),
        "MessageExport" to MessageExport.serializer(),
        "MessageSent" to MessageSent.serializer(),
        "Meta" to Meta.serializer(),
        "Notification" to Notification.serializer(),
        "OAuthStarted" to OAuthStarted.serializer(),
        "TurnStop" to TurnStop.serializer(),
        "Upload" to Upload.serializer(),
        "Work" to Work.serializer(),
        "WorkChangePage" to WorkChangePage.serializer(),
        "WorkPage" to WorkPage.serializer(),
        "Error" to ApiError.serializer(),
    )

    @Test
    fun `the package is the version pinned and every file is what the manifest says`() {
        assertEquals(VendoredContract.PACKAGE_NAME, manifest["name"]!!.jsonPrimitive.content)
        assertEquals(VendoredContract.PACKAGE_VERSION, manifest["version"]!!.jsonPrimitive.content, "the pin moves only with the package")
        assertEquals(VendoredContract.API, manifest["api"]!!.jsonPrimitive.content)

        val listed = mutableSetOf("manifest.json")
        for (entry in manifest["files"]!!.jsonArray.map { it.jsonObject }) {
            val path = entry["path"]!!.jsonPrimitive.content
            listed += path
            val file = File(packageDir, path)
            assertTrue(file.isFile, "$path is in the manifest and not in the package")
            val bytes = file.readBytes()
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertEquals(entry["sha256"]!!.jsonPrimitive.content, digest, "$path is not what the manifest says")
            assertEquals(entry["bytes"]!!.jsonPrimitive.longOrNull, bytes.size.toLong(), "$path")
        }
        val present = packageDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(packageDir).invariantSeparatorsPath }.toSet()
        assertEquals(listed, present, "a file is in the package and not in the manifest, or the other way round")
    }

    @Test
    fun `every response, refusal and live event decodes with the generated models`() {
        val responses = entries("response")
        val errors = entries("error")
        val events = entries("event")
        assertEquals(60, responses.size, "a real answer of every JSON operation")
        assertEquals(48, errors.size, "a refusal for every documented code")
        assertEquals(5, events.size)
        for (entry in responses + errors + events) {
            val path = entry["path"]!!.jsonPrimitive.content
            val schema = entry["schema"]!!.jsonPrimitive.content
            val serializer = schemas[schema] ?: throw AssertionError("$path is a $schema, which this test does not decode yet: add it to schemas")
            try {
                json.decodeFromString(serializer, read(path))
            } catch (e: Exception) {
                fail("$path does not decode as $schema: ${e.message}")
            }
        }
    }

    @Test
    fun `every answer as a newer server sends it still decodes`() {
        val compat = entries("forward-compat")
        assertEquals(66, compat.size)
        for (entry in compat) {
            val path = entry["path"]!!.jsonPrimitive.content
            val schema = entry["schema"]!!.jsonPrimitive.content
            val serializer = schemas[schema] ?: fail("$path is a $schema, which this test does not decode yet: add it to schemas")
            try {
                json.decodeFromString(serializer, read(path))
            } catch (e: Exception) {
                fail("$path does not decode as $schema: ${e.message}")
            }
        }
    }

    @Test
    fun `an inbox of kinds this client does not know is shown by its title`() {
        val page = json.decodeFromString(InboxPage.serializer(), read("examples/forward-compat/listInbox.json"))
        assertTrue(page.items.isNotEmpty())
        for (item in page.items) {
            assertEquals("added-later", item.kind)
            val view = InboxDecisionItem.from(item)
            assertTrue(view is InboxDecisionItem.Other, "${item.id} is not a kind this client knows")
            assertEquals("added-later", (view as InboxDecisionItem.Other).rawKind)
            assertTrue(view.summary.isNotEmpty(), "and still has its words")
        }
    }

    @Test
    fun `the real inbox maps to what may be done with each item`() {
        val page = json.decodeFromString(InboxPage.serializer(), read("examples/responses/listInbox.json"))
        val views = page.items.map { InboxDecisionItem.from(it) }
        assertEquals(page.items.map { it.id }, views.map { it.id })
        for ((item, view) in page.items.zip(views)) {
            assertEquals(item.actions, view.actions, "the server's word on what may be done is not second-guessed")
            assertEquals(item.stepUpRequired, view.stepUpRequired)
        }
        val approval = views.filterIsInstance<InboxDecisionItem.ToolApproval>().first()
        assertTrue(approval.approvalId.isNotBlank())
        assertTrue(approval.description.isNotEmpty(), "the action exactly as it will run")
        val draft = views.filterIsInstance<InboxDecisionItem.OutboxDraft>().first()
        assertTrue(draft.draftBody.orEmpty().isNotEmpty())
        val question = views.filterIsInstance<InboxDecisionItem.Question>().first()
        assertTrue(question.may("answer"))
    }

    @Test
    fun `changes of a type this client does not know, and a sequence past 2 to the 32nd`() {
        val changes = json.decodeFromString(Changes.serializer(), read("examples/forward-compat/getChanges.json"))
        assertTrue(changes.items.all { it.type == "added-later" })
        assertTrue(changes.durableSeq > 1L shl 32, "a 64-bit sequence decodes")
        val real = json.decodeFromString(Changes.serializer(), read("examples/responses/getChanges.json"))
        assertTrue(real.items.all { it.seq > 0 && it.op in setOf("upsert", "delete") })
        assertEquals(false, real.reset)
    }

    @Test
    fun `the real answers are what the server says`() {
        val me = json.decodeFromString(Me.serializer(), read("examples/responses/getMe.json"))
        assertEquals("personal", me.credential.kind, "role is the person's; kind is the credential's")
        assertTrue(me.role in setOf("viewer", "driver", "admin"))
        val signedIn = json.decodeFromString(DeviceSignIn.serializer(), read("examples/responses/exchangeOAuthCode.json"))
        assertEquals("authenticated", signedIn.status)
        assertEquals("Bearer", signedIn.tokens?.tokenType)
        assertTrue(signedIn.tokens!!.deviceId.isNotEmpty())
        val meta = json.decodeFromString(Meta.serializer(), read("examples/responses/getMeta.json"))
        // The package can retain a captured response from an earlier server in the same API major.
        val (fixtureMajor, fixtureMinor) = meta.api.split(".").map(String::toInt)
        val (contractMajor, contractMinor) = VendoredContract.API.split(".").map(String::toInt)
        assertEquals(contractMajor, fixtureMajor)
        assertTrue(fixtureMinor in 0..contractMinor)
        val agents = json.decodeFromString(AgentPage.serializer(), read("examples/responses/listAgents.json"))
        assertTrue(agents.items.all { it.title != it.name }, "an agent's title is not its name, and not a role")
    }

    @Test
    fun `messages map onto the timeline from their kind`() {
        val page = json.decodeFromString(MessagePage.serializer(), read("examples/responses/listMessages.json"))
        val timeline = page.items.map { it.toDomain() }
        assertEquals(page.items.map { it.id }, timeline.map { it.id })
        for ((message, drawn) in page.items.zip(timeline)) {
            val expected = when (message.kind) {
                "person" -> "user"
                "notice", "status" -> "system"
                else -> "assistant"
            }
            assertEquals(expected, drawn.role.rawValue, "${message.id} is drawn as ${message.kind}")
            assertEquals(message.at?.isoInstant(), drawn.createdAt)
            assertEquals(message.sidePoint, drawn.sidePoint)
            assertEquals(message.sidechats.orEmpty(), drawn.sidechats)
        }
        assertTrue(timeline.any { it.role.rawValue == "assistant" && it.text.isNotEmpty() })
        assertEquals("user", messageRoleFor("person").rawValue)
        assertEquals("assistant", messageRoleFor("added-later").rawValue, "a kind this client does not know is drawn, not dropped")
    }

    @Test
    fun `the board has the six states the contract names, in its order`() {
        val board = json.decodeFromString(Board.serializer(), read("examples/responses/getBoard.json"))
        assertEquals(listOf("open", "doing", "blocked", "review", "done", "dropped"), board.columns.map { it.id })
        val snapshot = board.toDomain()
        assertEquals(board.columns.map { it.total }, snapshot.columns.map { it.total })
        for (column in board.columns) {
            for (work in column.cards) {
                val item = work.toDomain()
                assertTrue(item.state is com.lumenopen.lumenbox.contract.OpenEnum.Known, "${work.state} is a state this client knows")
                assertEquals(work.waitsOnMe, item.waitsOnMe)
            }
        }
        assertEquals("open", WorkStateKind.OPEN.wireName)
    }

    @Test
    fun `a conversation stream decodes events and skips unknown kinds`() {
        val text = json.decodeFromString(ConversationEvent.serializer(), read("examples/events/streamConversation.text.json"))
        assertEquals("text", text.kind)
        assertEquals("Done.", text.text?.delta)
        val sent = json.decodeFromString(ConversationEvent.serializer(), read("examples/events/streamConversation.sent.json"))
        assertTrue(sent.sent?.id.orEmpty().isNotEmpty())
        val turn = json.decodeFromString(ConversationEvent.serializer(), read("examples/events/streamConversation.turn.json"))
        assertTrue(turn.turn?.state in setOf("started", "ended", "failed", "stopped"))
        val unknown = json.decodeFromString(ConversationEvent.serializer(), """{"kind":"added-later"}""")
        assertEquals("added-later", unknown.kind)
    }

    @Test
    fun `a wake tells of an inbox item or of work and nothing else`() {
        val notification = json.decodeFromString(Notification.serializer(), read("examples/responses/getNotification.json"))
        val wake = WakeNotification(
            seq = notification.seq,
            itemId = notification.itemId,
            kind = notification.kind,
            title = notification.title,
            body = notification.body,
            at = notification.at.isoInstant(),
            workId = notification.work?.id,
            workState = notification.work?.state,
        )
        if (wake.kind == "work") {
            assertEquals(notification.work?.id, wake.workId)
            assertEquals(null, wake.inboxId)
        } else {
            assertEquals(notification.itemId, wake.inboxId)
        }
        assertEquals(notification.seq.toString(), wake.seq.toString())
    }

    @Test
    fun `a step-up proof is two fields and nothing more`() {
        val proof = StepUpProof(keyId = "se-abc", signatureBase64Url = "AAEC").toWire()
        val encoded = json.encodeToString(com.lumenopen.lumenbox.generated.models.StepUpProof.serializer(), proof)
        assertEquals(setOf("keyId", "signature"), json.parseToJsonElement(encoded).jsonObject.keys)
    }

    private fun <T> keysOf(serializer: KSerializer<T>, value: T): Set<String> =
        json.parseToJsonElement(json.encodeToString(serializer, value)).jsonObject.keys

    @Test
    fun `what the app sends carries only what the contract names, and all it requires`() {
        val document = json.parseToJsonElement(read("openapi/v1.openapi.json")).jsonObject
        val schemasByName = document["components"]!!.jsonObject["schemas"]!!.jsonObject

        fun assertSendable(schema: String, keys: Set<String>) {
            val schemaObject = schemasByName[schema]!!.jsonObject
            val properties = schemaObject["properties"]!!.jsonObject.keys
            val required = schemaObject["required"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
            assertTrue(keys.containsAll(required), "$schema requires ${required - keys}")
            assertTrue(properties.containsAll(keys), "$schema does not take ${keys - properties}: the server answers api-param-unknown")
        }

        assertSendable(
            "OAuthStart",
            keysOf(OAuthStart.serializer(), OAuthStart(provider = "dt", codeChallenge = "c", codeChallengeMethod = "S256", redirectUri = "lumenbox://oauth/callback", state = "s")),
        )
        assertSendable(
            "OAuthExchange",
            keysOf(
                OAuthExchange.serializer(),
                OAuthExchange(code = "c", codeVerifier = "v", provider = "dt", redirectUri = "lumenbox://oauth/callback", deviceName = "Pixel", platform = "android", stepUpKeyId = "k", stepUpPublicKey = "p"),
            ),
        )
        assertSendable("DevicePairing", keysOf(DevicePairing.serializer(), DevicePairing(code = "c", deviceName = "Pixel", platform = "android")))
        assertSendable("TokenRefresh", keysOf(TokenRefresh.serializer(), TokenRefresh(refreshToken = "lbxr_x")))
        assertSendable(
            "ApprovalDecision",
            keysOf(
                ApprovalDecision.serializer(),
                ApprovalDecision(decision = "allow", scope = ApprovalGrantScope.SESSION.wireName, reason = null, stepUp = com.lumenopen.lumenbox.generated.models.StepUpProof("k", "s")),
            ),
        )
        assertSendable("ApprovalDecision", keysOf(ApprovalDecision.serializer(), ApprovalDecision(decision = "deny", reason = "no")))
        assertSendable("InboxAnswer", keysOf(InboxAnswer.serializer(), InboxAnswer(action = "answer", text = "yes")))
        assertSendable("InboxReplyDecision", keysOf(InboxReplyDecision.serializer(), InboxReplyDecision(action = "resend", recoveryToken = "preview")))
        assertSendable("InboxAnswer", keysOf(InboxAnswer.serializer(), InboxAnswer(action = "save", value = "v", stepUp = com.lumenopen.lumenbox.generated.models.StepUpProof("k", "s"))))
        assertSendable("WorkDecision", keysOf(WorkDecision.serializer(), WorkDecision(decision = "put-off", until = OffsetDateTime.parse("2026-11-29T10:00:00Z"), note = "later")))
        assertSendable("StartSidechat", keysOf(StartSidechat.serializer(), StartSidechat(sidePoint = "a".repeat(32), clientMessageId = "client-1", text = "hi")))
        assertSendable("SendMessage", keysOf(SendMessage.serializer(), SendMessage(clientMessageId = "c", text = "hi", attachmentIds = listOf("u1"))))
        assertSendable("CardAction", keysOf(CardAction.serializer(), CardAction(clientMessageId = "c", surfaceId = "s", action = "press", contextJson = "{}")))
        assertSendable("DevicePushRequest", keysOf(DevicePushRequest.serializer(), DevicePushRequest(pushToken = "LumenPushToken[x]", connId = "conn_1", level = "needs-you", quietFrom = "22:00", quietUntil = "08:00", timeZone = "Asia/Shanghai")))
        assertSendable("DesktopTicketRequest", keysOf(DesktopTicketRequest.serializer(), DesktopTicketRequest(mode = "view")))

        // A null is left out rather than sent.
        assertEquals(setOf("decision"), keysOf(ApprovalDecision.serializer(), ApprovalDecision(decision = "allow")))
        assertEquals(setOf("action", "text"), keysOf(com.lumenopen.lumenbox.generated.models.InboxAnswer.serializer(), InboxAnswer(action = "answer", text = "yes")))
    }

    @Test
    fun `a stream frame of a kind this client does not know changes nothing`() {
        val coordinator = nothingConfigured()
        val frame = SseFrame(event = "added-later", data = """{"kind":"added-later"}""")
        assertEquals(ConversationStreamEffect.NONE, coordinator.applyConversationStreamFrame("c1", frame))
        assertEquals(ConversationStreamEffect.MESSAGES_CHANGED, coordinator.applyConversationStreamFrame("c1", SseFrame(event = "message", data = """{"kind":"message","message":{"id":"m1"}}""")))
        assertEquals(ConversationStreamEffect.TURN_ENDED, coordinator.applyConversationStreamFrame("c1", SseFrame(event = "turn", data = """{"kind":"turn","turn":{"state":"ended"}}""")))
    }

    private fun nothingConfigured(): com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator {
        val root = java.nio.file.Files.createTempDirectory("lumenbox-contract").toFile()
        val store = com.lumenopen.lumenbox.storage.InstallationStore(com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault(), root)
        return com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator(
            connectionId = "c",
            store = store,
            transportProvider = { null },
        )
    }
}
