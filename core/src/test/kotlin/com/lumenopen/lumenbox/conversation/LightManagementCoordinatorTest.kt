package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.conversation.PlannedCreateConversationRequest
import com.lumenopen.lumenbox.conversation.PlannedPatchRoutineRequest
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.SendTracing
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LightManagementCoordinatorTest {

    private fun newTestStore(tmpDir: File, tracing: SendTracing? = null): InstallationStore {
        val vault = InMemoryKeyStoreVault()
        val store = InstallationStore(vault, File(tmpDir, "store"), tracing)
        store.addConnection(
            InstallationConnection(
                id = "conn_alpha",
                connId = "c_alpha",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Alpha Org",
                serverOriginOrRelayUrl = "https://alpha.lumenbox.example",
            )
        )
        return store
    }

    @Test
    fun `ComposerLexicalTriggerParser detects leading slash skill and boundary @Agent mentions without false-triggering on URLs or emails`() {
        // 1. Slash command at start of input
        val slashRoot = ComposerLexicalTriggerParser.detect("/")
        assertNotNull(slashRoot)
        assertEquals(ComposerLexicalTriggerKind.SLASH_SKILL, slashRoot!!.kind)
        assertEquals("", slashRoot.query)

        val slashQuery = ComposerLexicalTriggerParser.detect("  /rev")
        assertNotNull(slashQuery)
        assertEquals(ComposerLexicalTriggerKind.SLASH_SKILL, slashQuery!!.kind)
        assertEquals("rev", slashQuery.query)

        // URLs and file paths must NOT trigger slash skill drawer
        assertNull(ComposerLexicalTriggerParser.detect("请看 https://lumenbox.example/api/v1"))
        assertNull(ComposerLexicalTriggerParser.detect("检查 src/host/main.ts"))
        // Once space is typed after /skill, slash trigger closes unless @mention starts
        assertNull(ComposerLexicalTriggerParser.detect("/review 这段代码"))

        // 2. @Agent mention at start, after whitespace, or after Chinese/ASCII punctuation
        val mentionStart = ComposerLexicalTriggerParser.detect("@cod")
        assertNotNull(mentionStart)
        assertEquals(ComposerLexicalTriggerKind.AGENT_MENTION, mentionStart!!.kind)
        assertEquals("cod", mentionStart.query)

        val mentionMid = ComposerLexicalTriggerParser.detect("请先分析日志，@sec", cursorIndex = 11)
        assertNotNull(mentionMid)
        assertEquals(ComposerLexicalTriggerKind.AGENT_MENTION, mentionMid!!.kind)
        assertEquals("sec", mentionMid.query)

        // Email address must NOT trigger @Agent mention
        assertNull(ComposerLexicalTriggerParser.detect("联系 ops@lumenbox.example 处理"))

        // 3. Apply replacements cleanly preserving surrounding text
        val textWithSuffix = "请 @cod 协助审查"
        val midTrigger = ComposerLexicalTriggerParser.detect(textWithSuffix, cursorIndex = 6)!!
        val (updatedMention, mentionCursor) = ComposerLexicalTriggerParser.applyAgentMention(
            originalText = textWithSuffix,
            trigger = midTrigger,
            agentNameOrId = "Code Reviewer",
        )
        assertEquals("请 @Code_Reviewer  协助审查", updatedMention)
        assertEquals("请 @Code_Reviewer ".length, mentionCursor)

        val (updatedSkill, skillCursor) = ComposerLexicalTriggerParser.applySlashSkill(
            originalText = "/rev",
            trigger = ComposerLexicalTriggerParser.detect("/rev")!!,
            skill = SlashSkillSummary(name = "review", summary = "Code review", argumentHint = "<PR>"),
        )
        assertEquals("/review <PR> ", updatedSkill)
        assertEquals("/review <PR> ".length, skillCursor)

        // 4. Filter agents & skills
        val roster = listOf(
            AgentDesktopSummary(id = "coder", name = "工程研发", title = "Full-stack Kotlin/TS", status = "idle", hasDesktop = true),
            AgentDesktopSummary(id = "ops", name = "值班管家", title = "Infra & SRE", status = "busy", hasDesktop = false),
        )
        assertEquals(listOf("ops"), ComposerLexicalTriggerParser.filterAgents(roster, "sre").map { it.id })
        val skills = listOf(
            SlashSkillSummary(name = "review", summary = "代码审查"),
            SlashSkillSummary(name = "deploy-check", summary = "发布前门禁核验"),
        )
        assertEquals(listOf("deploy-check"), ComposerLexicalTriggerParser.filterSkills(skills, "/门禁").map { it.name })
    }

    @Test
    fun `undelivered conversation drafts leave no placeholder and retry with a stable idempotency key`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2270-conv").toFile()
        try {
            val store = newTestStore(tmpDir, SendTracing(true, { "enabled" }) { 1700000000000L })
            val traces = mutableListOf<String?>()
            var onlineTransport: ApiTransport? = null
            val capturedRequests = mutableListOf<Pair<String?, PlannedCreateConversationRequest>>()

            val lightCoord = LightManagementCoordinator(
                connectionId = "conn_alpha",
                store = store,
                transportProvider = { onlineTransport },
                clock = { Instant.parse("2026-04-18T10:00:00Z") },
            )
            val convCoord = ConversationAndBoardCoordinator(
                connectionId = "conn_alpha",
                store = store,
                transportProvider = { onlineTransport },
            )

            fun meta(supported: Boolean) = TransportResponse(200, emptyMap(), """
                {"api":"1.7","server":"0.4","installation":{"mode":"organisation"},
                 "capabilities":[${if (supported) "\"createConversation\"" else ""}],"preview":[]}
            """.trimIndent().toByteArray())
            for (status in listOf(404, 405)) {
                onlineTransport = ApiTransport { request ->
                    if (request.path == "/api/v1/meta") meta(true) else TransportResponse(status, emptyMap(), byteArrayOf())
                }
                assertTrue(lightCoord.refreshConversationCreationSupport())
                try {
                    lightCoord.createConversation(primaryAgentId = "coder", initialText = "draft")
                    error("An unsupported endpoint cannot create a conversation")
                } catch (_: ConversationCreationUnavailable) {
                    assertFalse(lightCoord.canCreateConversation())
                    assertTrue(convCoord.readCachedConversations().isEmpty())
                    val draft = lightCoord.undeliveredConversations().single()
                    assertEquals("draft", draft.text)
                    lightCoord.deleteUndeliveredConversation(draft.key)
                    assertEquals(0, lightCoord.pendingCreateConversationCount())
                }
            }
            var failFirstAttempt = true
            onlineTransport = ApiTransport transport@{ req: TransportRequest ->
                if (req.path == "/api/v1/meta") return@transport meta(true)
                val parsed = LumenBoxJson.default.decodeFromString(
                    PlannedCreateConversationRequest.serializer(),
                    String(req.body ?: ByteArray(0), StandardCharsets.UTF_8),
                )
                traces += req.authenticatedHeaders()["X-LumenBox-Send-Trace"]
                capturedRequests.add(req.idempotencyKey to parsed)
                if (failFirstAttempt) {
                    failFirstAttempt = false
                    throw IllegalStateException("Simulated socket reset")
                }
                val respJson = """
                    {
                      "conversation": {
                        "id": "conv_srv_9001",
                        "title": "排查构建超时根因",
                        "agentId": "coder",
                        "agentName": "工程研发",
                        "participantAgentIds": ["coder", "reviewer", "qa"],
                        "updatedAt": "2026-04-18T10:00:05Z",
                        "running": true,
                        "lastMessagePreview": "@reviewer @qa 请一起排查构建超时根因"
                      },
                      "initialMessage": {
                        "id": "msg_srv_1",
                        "conversationId": "conv_srv_9001",
                        "clientMessageId": "cmsg_init_cconv_fixed_01",
                        "role": "user",
                        "text": "@reviewer @qa 请一起排查构建超时根因",
                        "createdAt": "2026-04-18T10:00:05Z"
                      }
                    }
                """.trimIndent()
                TransportResponse(
                    statusCode = 201,
                    headers = mapOf("content-type" to "application/json"),
                    body = respJson.toByteArray(StandardCharsets.UTF_8),
                )
            }

            assertTrue(lightCoord.refreshConversationCreationSupport())
            try {
                lightCoord.createConversation(
                    primaryAgentId = "coder",
                    primaryAgentName = "工程研发",
                    participantAgentIds = listOf("coder", "reviewer", "qa"),
                    templateId = "tpl_code_diagnose",
                    initialText = "@reviewer @qa 请一起排查构建超时根因",
                    explicitClientConversationKey = "cconv_fixed_01",
                )
                error("A network failure must not appear successful")
            } catch (_: ConversationCreationUndelivered) {
                assertTrue(convCoord.readCachedConversations().isEmpty())
            }
            assertEquals(1, lightCoord.pendingCreateConversationCount())
            val restored = LightManagementCoordinator("conn_alpha", store, { onlineTransport })
            assertEquals("cconv_fixed_01", restored.undeliveredConversations().single().key)

            // Second flush succeeds -> migrates placeholder ID to server ID & clears pending queue
            val flushed = lightCoord.flushPendingConversationCreations()
            assertEquals(1, flushed.size)
            assertEquals("conv_srv_9001", flushed.single().id)
            assertEquals(0, lightCoord.pendingCreateConversationCount())

            assertEquals(2, capturedRequests.size)
            assertTrue(traces.first()!!.matches(Regex("v1:android-gms:[a-f0-9]{12}4[a-f0-9]{3}[89ab][a-f0-9]{15}:1700000000000")))
            assertEquals(traces.first(), traces.last())
            assertNotNull(capturedRequests[0].first)
            assertEquals(capturedRequests[0].first, capturedRequests[1].first, "Idempotency-Key must remain identical across retries")
            assertEquals(listOf("coder", "reviewer", "qa"), capturedRequests[1].second.participantAgentIds)
            assertEquals("tpl_code_diagnose", capturedRequests[1].second.templateId)

            // Placeholder conversation was replaced cleanly by conv_srv_9001
            val cachedAfterFlush = convCoord.readCachedConversations()
            assertEquals(listOf("conv_srv_9001"), cachedAfterFlush.map { it.id })
            assertEquals("工程研发", cachedAfterFlush.single().agentName)
            assertTrue(convCoord.readCachedMessages("local_conv_cconv_fixed_01").isEmpty())
            val serverMsgs = convCoord.readCachedMessages("conv_srv_9001")
            assertEquals(1, serverMsgs.size)
            assertFalse(serverMsgs.single().pendingSend)
            assertEquals(0L, convCoord.currentDurableSeq(), "the planned operation's answer names no position in the ledger")
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `sidechat capability is independent of starting a main conversation and clears on downgrade`() = runTest {
        val directory = Files.createTempDirectory("sidechat-support").toFile()
        try {
            val store = newTestStore(directory)
            var operation = "startSidechat"
            val transport = ApiTransport {
                TransportResponse(200, body = """
                    {"api":"1.33","server":"0.5.24","installation":{"mode":"organisation"},
                     "capabilities":["$operation"],"preview":[]}
                """.trimIndent().toByteArray())
            }
            val coordinator = LightManagementCoordinator("conn_alpha", store, { transport })
            assertEquals(false, coordinator.canStartSidechat())
            assertEquals(false, coordinator.refreshConversationCreationSupport())
            assertTrue(coordinator.canStartSidechat())
            operation = "startConversation"
            assertTrue(coordinator.refreshConversationCreationSupport())
            assertEquals(false, coordinator.canStartSidechat())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `released startConversation sends one message to the agent main and retries idempotently`() = runTest {
        val directory = Files.createTempDirectory("lumenbox-stable-start").toFile()
        try {
            val store = newTestStore(directory)
            val requests = mutableListOf<TransportRequest>()
            var result = 0
            val transport = ApiTransport { request ->
                when (request.path) {
                    "/api/v1/meta" -> TransportResponse(200, body = """
                        {"api":"1.27","server":"0.4.28","installation":{"mode":"organisation"},
                         "capabilities":["listConversations","startConversation"],"preview":[]}
                    """.trimIndent().toByteArray())
                    "/api/v1/conversations" -> {
                        assertEquals("POST", request.method)
                        requests += request
                        val body = Json.parseToJsonElement(requireNotNull(request.body).decodeToString()).jsonObject
                        val messageId = body.getValue("clientMessageId").jsonPrimitive.content
                        when (result) {
                            0 -> throw java.io.IOException("Disconnected before acknowledgement")
                            404 -> TransportResponse(404, body = """{"code":"api-not-found","error":"Not found"}""".toByteArray())
                            else -> TransportResponse(200, body = """
                                {"conversation":{"id":"main-for-ada","agentId":"ada","agentName":"Ada",
                                 "kind":"main","title":"Ada","running":false,"canWrite":true},
                                 "sent":{"messageId":"sent-first","clientMessageId":"$messageId",
                                 "conversationId":"main-for-ada","acceptedAt":"2026-04-18T10:00:05Z"}}
                            """.trimIndent().toByteArray())
                        }
                    }
                    else -> error("Unexpected request ${request.path}")
                }
            }
            val coordinator = LightManagementCoordinator("conn_alpha", store, { transport })
            val chat = ConversationAndBoardCoordinator("conn_alpha", store, { transport })
            assertTrue(coordinator.refreshConversationCreationSupport())
            assertEquals(ConversationStartMode.SEND_TO_AGENT, coordinator.conversationStartMode())

            val blank = runCatching { coordinator.createConversation(primaryAgentId = "ada", initialText = " ") }
            assertEquals(LightManagementProblem.FIRST_MESSAGE_REQUIRED, (blank.exceptionOrNull() as LightManagementException).reason)
            val multi = runCatching {
                coordinator.createConversation("ada", participantAgentIds = listOf("helper"), initialText = "Hello")
            }
            assertTrue(multi.exceptionOrNull() is ConversationCreationUnavailable)
            assertEquals(0, coordinator.pendingCreateConversationCount())
            assertTrue(requests.isEmpty())

            val revision = requireNotNull(coordinator.conversationDeliveryRevision)
            val disconnected = runCatching { coordinator.createConversation("ada", initialText = "Hello Ada") }
            assertTrue(disconnected.exceptionOrNull() is ConversationCreationUndelivered)
            assertTrue(chat.readCachedConversations().isEmpty())
            val key = coordinator.undeliveredConversations().single().key
            val restored = LightManagementCoordinator("conn_alpha", store, { transport })
            assertTrue(restored.hasAutomaticallyRetriableConversationDrafts())
            result = 404
            assertTrue(restored.flushPendingConversationCreations().isEmpty())
            assertFalse(restored.hasAutomaticallyRetriableConversationDrafts())
            assertEquals(ConversationStartMode.SEND_TO_AGENT, restored.conversationStartMode())
            assertTrue(restored.flushPendingConversationCreations().isEmpty())
            assertEquals(0L, revision.value)
            assertEquals(key, coordinator.undeliveredConversations().single().key)
            assertEquals(2, requests.size, "A missing target leaves a manual draft, not repeated automatic sends")

            result = 200
            val opened = restored.retryUndeliveredConversation(key)!!
            assertEquals(1L, revision.value)
            assertEquals("main-for-ada", opened.id)
            assertEquals("main", opened.kind)
            assertEquals(0, restored.pendingCreateConversationCount())
            val first = chat.readCachedMessages(opened.id).single()
            assertEquals("sent-first", first.id)
            assertEquals("Hello Ada", first.text)
            assertEquals("2026-04-18T10:00:05Z", first.createdAt)
            assertFalse(first.pendingSend)
            assertEquals(3, requests.size)
            for (request in requests) {
                val body = Json.parseToJsonElement(requireNotNull(request.body).decodeToString()).jsonObject
                assertEquals(setOf("clientMessageId", "agentId", "text"), body.keys)
                assertEquals("ada", body.getValue("agentId").jsonPrimitive.content)
                assertEquals("Hello Ada", body.getValue("text").jsonPrimitive.content)
                assertEquals(first.clientMessageId, body.getValue("clientMessageId").jsonPrimitive.content)
                assertNotNull(request.idempotencyKey)
                assertEquals(requests.first().idempotencyKey, request.idempotencyKey)
            }

            requests.clear()
            result = 0
            val lost = runCatching { coordinator.createConversation("ada", initialText = "Hello again") }
            assertTrue(lost.exceptionOrNull() is ConversationCreationUndelivered)
            assertEquals(1L, revision.value)
            result = 200
            assertEquals(opened.id, restored.flushPendingConversationCreations().single().id)
            assertEquals(2L, revision.value)
            assertTrue(coordinator.undeliveredConversations().isEmpty())
            assertEquals(opened.id, chat.readCachedConversations().single().id)
            assertTrue(restored.flushPendingConversationCreations().isEmpty())
            assertEquals(2, requests.size)
            assertEquals(requests.first().idempotencyKey, requests.last().idempotencyKey)
            assertTrue(requests.first().body.contentEquals(requests.last().body))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `legacy follow-ups stay visible until creation succeeds and send to the new conversation`() = runTest {
        val directory = Files.createTempDirectory("lumenbox-legacy-draft").toFile()
        try {
            val store = newTestStore(directory)
            val localId = "local_conv_old"
            val sentPaths = mutableListOf<String>()
            var canDeliver = false
            val transport = ApiTransport { request ->
                when (request.path) {
                    "/api/v1/meta" -> TransportResponse(200, body = """
                        {"api":"1.7","server":"0.4","installation":{"mode":"organisation"},
                         "capabilities":["createConversation"],"preview":[]}
                    """.trimIndent().toByteArray())
                    "/api/v1/conversations" -> {
                        if (!canDeliver) throw java.io.IOException("Offline")
                        TransportResponse(201, body = """
                            {"conversation":{"id":"conv_server","title":"Draft","agentId":"coder"}}
                        """.trimIndent().toByteArray())
                    }
                    "/api/v1/conversations?limit=50" -> TransportResponse(200, body = """{"items":[]}""".toByteArray())
                    else -> {
                        sentPaths += request.path
                        TransportResponse(200, body = """
                            {"messageId":"accepted","clientMessageId":"follow-up","conversationId":"conv_server",
                             "acceptedAt":"2026-04-18T10:00:00Z"}
                        """.trimIndent().toByteArray())
                    }
                }
            }
            val drafts = LightManagementCoordinator("conn_alpha", store, { transport })
            val chat = ConversationAndBoardCoordinator("conn_alpha", store, { transport })
            assertTrue(drafts.refreshConversationCreationSupport())
            val staged = runCatching { drafts.createConversation(primaryAgentId = "coder", explicitClientConversationKey = "old") }
            assertTrue(staged.exceptionOrNull() is ConversationCreationUndelivered)
            store.openOfflineStore("conn_alpha").putJson(
                "conversationsSnapshot", "items", ListSerializer(ConversationSummary.serializer()),
                listOf(ConversationSummary(id = localId, title = "Draft", agentId = "coder", updatedAt = "2026-04-18T10:00:00Z")),
            )
            chat.sendMessageWithAttachments(localId, "Follow-up", emptyList(), explicitClientMessageId = "follow-up")

            assertTrue(drafts.flushPendingConversationCreations().isEmpty())
            assertEquals(localId, chat.refreshConversations().single().id)
            assertEquals("Follow-up", chat.readCachedMessages(localId).single().text)
            assertTrue(sentPaths.isEmpty())

            canDeliver = true
            assertEquals("conv_server", drafts.flushPendingConversationCreations().single().id)
            assertTrue(chat.readCachedMessages(localId).isEmpty())
            assertEquals("follow-up", chat.readCachedMessages("conv_server").single().clientMessageId)
            assertEquals(1, chat.flushPendingConversationsQueue())
            assertEquals(listOf("/api/v1/conversations/conv_server/messages"), sentPaths)
            assertEquals(0, chat.pendingPromptCount())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `templates and agents refresh cleanly and templates fall back to DefaultStarterTemplates on 404`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2270-tpl").toFile()
        try {
            val store = newTestStore(tmpDir)
            var templatesStatus = 404
            val transport = ApiTransport { req ->
                when (req.path) {
                    "/api/v1/agents?limit=50" -> TransportResponse(
                        statusCode = 200,
                        headers = emptyMap(),
                        body = """{"items":[{"id":"main","name":"主控管家","title":"Coordinator","boxId":"box_1","boxName":"Home","teams":[],"status":"idle","isHome":true,"hasDesktop":true}]}"""
                            .toByteArray(StandardCharsets.UTF_8),
                    )
                    "/api/v1/templates" -> if (templatesStatus == 404) {
                        TransportResponse(statusCode = 404, headers = emptyMap(), body = ByteArray(0))
                    } else {
                        TransportResponse(
                            statusCode = 200,
                            headers = emptyMap(),
                            body = """{"items":[{"id":"srv_tpl_1","title":"周报汇总","promptTemplate":"请汇总本周合并 PR：","recommendedAgentId":"main","category":"团队"}]}"""
                                .toByteArray(StandardCharsets.UTF_8),
                        )
                    }
                    else -> TransportResponse(statusCode = 404, headers = emptyMap(), body = ByteArray(0))
                }
            }

            val coord = LightManagementCoordinator(
                connectionId = "conn_alpha",
                store = store,
                transportProvider = { transport },
            )

            val agents = coord.refreshAgents()
            assertEquals(1, agents.size)
            assertEquals("主控管家", agents.single().name)
            assertTrue(agents.single().hasDesktop)
            assertEquals("box_1", agents.single().boxId)
            assertNull(coord.readCachedAgents().single().boxId)

            // 404 falls back to DefaultStarterTemplates without throwing
            val fallbackTemplates = coord.refreshTemplates()
            assertEquals(DefaultStarterTemplates.items, fallbackTemplates)

            // Server upgrade to 200 replaces with server-supplied templates and persists to encrypted store
            templatesStatus = 200
            val liveTemplates = coord.refreshTemplates()
            assertEquals(listOf("srv_tpl_1"), liveTemplates.map { it.id })
            assertEquals(listOf("srv_tpl_1"), coord.readCachedTemplates().map { it.id })

        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `skill completion uses the current Agent and locale and clears its cache on denied access`() = runTest {
        val directory = Files.createTempDirectory("lumenbox-agent-skills").toFile()
        try {
            val store = newTestStore(directory)
            var denyWriter = false
            var online = true
            val transport = ApiTransport { req ->
                assertEquals("GET", req.method)
                assertEquals("zh-CN", req.headers["Accept-Language"])
                when (req.path) {
                    "/api/v1/skills?agentId=writer%40shared" -> if (denyWriter) TransportResponse(404) else
                        TransportResponse(200, body = """{"items":[{"slug":"read-only-review","name":"审核","description":"只读审查","useText":"使用审核技能。"}]}""".toByteArray())
                    "/api/v1/skills?agentId=coder" -> TransportResponse(
                        200, body = """{"items":[{"name":"build","summary":"Compile","argumentHint":"<target>"}]}""".toByteArray(),
                    )
                    "/api/v1/skills?agentId=empty" -> TransportResponse(200, body = """{"items":[]}""".toByteArray())
                    else -> error("Unexpected skill query: ${req.path}")
                }
            }
            val coord = LightManagementCoordinator("conn_alpha", store, { transport.takeIf { online } })
            val writer = coord.refreshSkills("writer@shared", "zh-CN")
            val skill = ComposerLexicalTriggerParser.filterSkills(writer, "read-only").single()
            assertEquals("审核", skill.name)
            assertEquals("只读审查", skill.summary)
            val input = "/rea"
            val trigger = requireNotNull(ComposerLexicalTriggerParser.detect(input))
            assertEquals("使用审核技能。" to "使用审核技能。".length, ComposerLexicalTriggerParser.applySlashSkill(input, trigger, skill))
            assertTrue(coord.readCachedSkills("coder", "zh-CN").isEmpty())
            assertEquals("<target>", coord.refreshSkills("coder", "zh-CN").single().argumentHint)
            assertTrue(coord.refreshSkills("empty", "zh-CN").isEmpty())

            online = false
            assertEquals(writer, coord.refreshSkills("writer@shared", "zh-CN"))
            assertTrue(coord.refreshSkills("writer@shared", "en-US").isEmpty())
            online = true
            denyWriter = true
            assertTrue(runCatching { coord.refreshSkills("writer@shared", "zh-CN") }.isFailure)
            assertTrue(coord.readCachedSkills("writer@shared", "zh-CN").isEmpty())
            assertEquals("build", coord.readCachedSkills("coder", "zh-CN").single().name)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `Routine optimistic pause, resume, and mute commit on 200 and roll back to exact prior snapshot on HTTP 500 or offline`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2270-routine").toFile()
        try {
            val store = newTestStore(tmpDir)
            var patchShouldFail500 = false
            var isOffline = false
            val patchPayloads = mutableListOf<PlannedPatchRoutineRequest>()

            val transport = ApiTransport { req ->
                when {
                    req.method == "GET" && req.path == "/api/v1/routines" -> {
                        val json = """
                            {
                              "items": [
                                {
                                  "id": "rt_morning",
                                  "name": "早间巡检日报",
                                  "agentId": "ops",
                                  "agentName": "值班管家",
                                  "schedule": "0 9 * * 1-5",
                                  "enabled": true,
                                  "nextRunAt": "2026-04-20T01:00:00Z",
                                  "lastRunAt": "2026-04-17T01:00:12Z",
                                  "lastStatus": "completed",
                                  "spendGuardPaused": false
                                },
                                {
                                  "id": "rt_budget_halted",
                                  "name": "高频舆情扫描",
                                  "agentId": "analyst",
                                  "schedule": "*/15 * * * *",
                                  "enabled": false,
                                  "kind":"schedule","mode":"auto","running":false,"failures":3,"described":"Every quarter hour",
                                  "lastRunAt":"2026-04-17T01:00:12Z",
                                  "hold":{"at":"2026-04-17T01:01:12Z","by":"host","code":"failures","reason":"Repeated failures"}
                                }
                              ]
                            }
                        """.trimIndent()
                        TransportResponse(200, emptyMap(), json.toByteArray(StandardCharsets.UTF_8))
                    }

                    req.method == "PATCH" && req.path == "/api/v1/routines/rt_morning" -> {
                        val patch = LumenBoxJson.default.decodeFromString(
                            PlannedPatchRoutineRequest.serializer(),
                            String(req.body ?: ByteArray(0), StandardCharsets.UTF_8),
                        )
                        assertEquals("""{"enabled":${patch.enabled}}""", String(req.body!!, StandardCharsets.UTF_8))
                        patchPayloads.add(patch)
                        if (patchShouldFail500) {
                            val errBody = """{"code":"ROUTINE_LOCKED","error":"Scheduler busy"}"""
                            TransportResponse(500, emptyMap(), errBody.toByteArray(StandardCharsets.UTF_8))
                        } else {
                            val updatedJson = """
                                {
                                  "id": "rt_morning",
                                  "name": "早间巡检日报",
                                  "agentId": "ops",
                                  "agentName": "值班管家",
                                  "schedule": "0 9 * * 1-5",
                                  "enabled": ${patch.enabled},
                                  "nextRunAt": "2026-04-20T01:00:00Z",
                                  "lastStatus": "completed"
                                }
                            """.trimIndent()
                            TransportResponse(200, emptyMap(), updatedJson.toByteArray(StandardCharsets.UTF_8))
                        }
                    }

                    else -> TransportResponse(404, emptyMap(), ByteArray(0))
                }
            }

            val coord = LightManagementCoordinator(
                connectionId = "conn_alpha",
                store = store,
                transportProvider = { if (isOffline) null else transport },
            )

            val initial = coord.refreshRoutines()
            assertEquals(2, initial.size)
            assertTrue(initial[0].enabled)
            assertEquals("Repeated failures", initial[1].hold?.reason)
            assertEquals("2026-04-17T01:00:12Z", initial[1].lastRunAt)
            assertEquals(null, initial[1].lastStatus)

            // 1. Successful optimistic pause (`enabled = false`)
            val optimisticSeenOnSuccess = mutableListOf<Boolean>()
            val afterPause = coord.setRoutinePatchOptimistic(
                routineId = "rt_morning",
                enabled = false,
                onOptimisticApplied = { list -> optimisticSeenOnSuccess.add(list.first().enabled) },
            )
            assertEquals(listOf(false), optimisticSeenOnSuccess)
            assertFalse(afterPause.first().enabled)
            assertFalse(coord.readCachedRoutines().first().enabled)

            // 2. Server HTTP 500 error triggers automatic rollback to exact prior snapshot (`enabled == false`)
            patchShouldFail500 = true
            val optimisticSeenOnFailure = mutableListOf<Boolean>()
            assertThrows(ApiEnvelopeException::class.java) {
                kotlinx.coroutines.runBlocking {
                    coord.setRoutinePatchOptimistic(
                        routineId = "rt_morning",
                        enabled = true,
                        onOptimisticApplied = { list -> optimisticSeenOnFailure.add(list.first().enabled) },
                    )
                }
            }
            assertEquals(listOf(true), optimisticSeenOnFailure, "UI sees immediate optimistic flip before server responds")
            val rolledBack = coord.readCachedRoutines().first()
            assertFalse(rolledBack.enabled)

            // 3. Offline attempt also rolls back cleanly
            patchShouldFail500 = false
            isOffline = true
            val offlineError = assertThrows(LightManagementException::class.java) {
                kotlinx.coroutines.runBlocking {
                    coord.setRoutinePatchOptimistic(routineId = "rt_morning", enabled = true)
                }
            }
            assertEquals(LightManagementProblem.ROUTINE_TOGGLE_OFFLINE, offlineError.reason)
            assertFalse(coord.readCachedRoutines().first().enabled, "Encrypted cache must remain rolled back when offline")

            // 4. The typed refusals carry their reason and their argument.
            val blankAgentError = assertThrows(LightManagementException::class.java) {
                kotlinx.coroutines.runBlocking {
                    coord.createConversation(primaryAgentId = "  ")
                }
            }
            assertEquals(LightManagementProblem.PRIMARY_AGENT_REQUIRED, blankAgentError.reason)

            val notFoundError = assertThrows(LightManagementException::class.java) {
                kotlinx.coroutines.runBlocking {
                    coord.setRoutinePatchOptimistic(routineId = "rt_missing", enabled = true)
                }
            }
            assertEquals(LightManagementProblem.ROUTINE_NOT_FOUND, notFoundError.reason)
            assertEquals("rt_missing", notFoundError.argument)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `held boxes are read from the current transport and never reused after access changes`() = runTest {
        val directory = Files.createTempDirectory("lumenbox-owned-boxes").toFile()
        try {
            var status = 200
            var body = """{"items":[{"id":"box-1","name":"Assistant","state":"ready","needsYou":0}]}"""
            var transport: ApiTransport? = ApiTransport { request ->
                assertEquals("GET", request.method)
                assertEquals("/api/v1/boxes", request.path)
                TransportResponse(statusCode = status, headers = emptyMap(), body = body.toByteArray(StandardCharsets.UTF_8))
            }
            val coordinator = LightManagementCoordinator("conn_alpha", newTestStore(directory), transportProvider = { transport })

            assertEquals(setOf("box-1"), coordinator.readHeldBoxIds())
            body = """{"items":[]}"""
            assertEquals(emptySet<String>(), coordinator.readHeldBoxIds())

            status = 404
            body = """{"error":{"code":"api-operation-unknown","message":"Unsupported"}}"""
            assertTrue(runCatching { coordinator.readHeldBoxIds() }.isFailure)
            transport = null
            assertEquals(emptySet<String>(), coordinator.readHeldBoxIds())
        } finally {
            directory.deleteRecursively()
        }
    }
}
