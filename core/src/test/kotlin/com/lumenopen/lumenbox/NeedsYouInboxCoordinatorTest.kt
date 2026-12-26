package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.contract.ApprovalGrantScope
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.StepUpProof
import com.lumenopen.lumenbox.generated.models.ApprovalDecision
import com.lumenopen.lumenbox.generated.models.DecisionAck
import com.lumenopen.lumenbox.generated.models.InboxAnswer
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.generated.models.WorkDecision
import com.lumenopen.lumenbox.inbox.InboxRefusedException
import com.lumenopen.lumenbox.inbox.InboxRefusal
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.ToolApprovalDecision
import com.lumenopen.lumenbox.inbox.WorkResolutionKind
import com.lumenopen.lumenbox.security.JcaP256StepUpSigner
import com.lumenopen.lumenbox.security.StepUpAuthenticationException
import com.lumenopen.lumenbox.security.StepUpCancelledException
import com.lumenopen.lumenbox.security.StepUpChallenge
import com.lumenopen.lumenbox.security.StepUpProblem
import com.lumenopen.lumenbox.security.StepUpVerifier
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.OffsetDateTime

/**
 * The inbox as the contract says it is answered (`src/web/client-api/inbox.ts`): an approval at
 * `POST /approvals/{approval.id}`, the rest at `POST /inbox/{id}/answer`, only the actions an item
 * offers, and a proof from the device's key over the server's own text where the answer has an
 * outside effect.
 */
class NeedsYouInboxCoordinatorTest {
    private val deviceId = "dev_sec_1"
    private val askedAt = OffsetDateTime.parse("2026-11-28T10:00:00Z")

    private fun ack(id: String, outcome: String): ByteArray =
        LumenBoxJson.default.encodeToString(DecisionAck.serializer(), DecisionAck(id = id, outcome = outcome, at = askedAt))
            .toByteArray(StandardCharsets.UTF_8)

    @Test
    fun `sixth page is cached and its question can be answered`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-question-answer-routing").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(
                InstallationConnection(
                    id = "org-sec",
                    connId = "c_sec",
                    kind = InstallationConnection.Kind.ORGANISATION,
                    displayName = "Security Corp",
                    serverOriginOrRelayUrl = "https://sec.lumenbox.example",
                )
            )
            var page = 0
            val coordinator = NeedsYouInboxCoordinator("org-sec", store, transportProvider = {
                ApiTransport { request ->
                    if (request.method == "POST") {
                        assertEquals("/api/v1/inbox/question%3Aq_501/answer", request.path)
                        TransportResponse(200, emptyMap(), ack("question:q_501", "answered"))
                    } else {
                        if (page > 0) assertTrue(request.path.endsWith("cursor=$page"))
                        val rows = (page * 100 + 1..minOf(++page * 100, 501)).map {
                            questionItem(id = "question:q_$it", title = "Region?", conversationId = "conv-a")
                        }
                        val body = InboxPage(items = rows, nextCursor = page.toString().takeIf { page < 6 })
                        TransportResponse(200, emptyMap(), LumenBoxJson.default.encodeToString(InboxPage.serializer(), body).toByteArray())
                    }
                }
            })
            val rows = coordinator.refreshInbox()
            assertEquals(501, rows.size)
            coordinator.answerQuestion(rows.last() as InboxDecisionItem.Question, "ap-east-1")
            assertEquals(500, coordinator.readCachedItems().size)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `answering a question routes and clears only its inbox item`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-question-answer-routing").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            store.addConnection(
                InstallationConnection(
                    id = "org-sec",
                    connId = "c_sec",
                    kind = InstallationConnection.Kind.ORGANISATION,
                    displayName = "Security Corp",
                    serverOriginOrRelayUrl = "https://sec.lumenbox.example",
                )
            )
            val inbox = listOf(
                questionItem(id = "question:q_1", title = "Which region?", conversationId = "conv-a"),
                questionItem(id = "question:q_2", title = "Which region?", conversationId = "conv-a"),
            )
            val requests = mutableListOf<TransportRequest>()
            val transport = ApiTransport { request ->
                requests += request
                when (request.method) {
                    "GET" -> TransportResponse(
                        200,
                        mapOf("etag" to "\"etag-question-inbox\""),
                        LumenBoxJson.default.encodeToString(
                            InboxPage.serializer(),
                            InboxPage(items = inbox),
                        ).toByteArray(StandardCharsets.UTF_8),
                    )
                    "POST" -> TransportResponse(200, emptyMap(), ack("question:q_1", "answered"))
                    else -> TransportResponse(404)
                }
            }
            val coordinator = NeedsYouInboxCoordinator(
                connectionId = "org-sec",
                store = store,
                transportProvider = { transport },
            )

            val answered = coordinator.refreshInbox().first { it.id == "question:q_1" } as InboxDecisionItem.Question
            coordinator.answerQuestion(answered, "ap-east-1")

            val post = requests.single { it.method == "POST" }
            assertEquals("/api/v1/inbox/question%3Aq_1/answer", post.path)
            val answer = LumenBoxJson.default.decodeFromString(
                InboxAnswer.serializer(),
                post.body!!.toString(StandardCharsets.UTF_8),
            )
            assertEquals("answer", answer.action)
            assertEquals("ap-east-1", answer.text)
            assertEquals(listOf("question:q_2"), coordinator.readCachedItems().map { it.id })
            assertEquals(1, store.findById("org-sec")!!.needsYouCount)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a device credential is asked for once or session, never always`() {
        assertEquals(setOf("once", "session"), ApprovalGrantScope.entries.map { it.wireName }.toSet())
        // The contract's own list for `ApprovalDecision.scope`.
        val document = LumenBoxJson.default.parseToJsonElement(
            File(System.getProperty("lumenbox.contract.dir") ?: "../contracts/lumenbox-contract", "openapi/v1.openapi.json").readText()
        ).jsonObject
        val scope = document["components"]!!.jsonObject["schemas"]!!.jsonObject["ApprovalDecision"]!!.jsonObject["properties"]!!.jsonObject["scope"]!!
        assertEquals(setOf("once", "session"), (scope.jsonObject["x-extensible-enum"] as kotlinx.serialization.json.JsonArray).map { it.toString().trim('"') }.toSet())
    }

    @Test
    fun `the inbox is read with an ETag, answered as each kind is, and the rest waits for the network`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2256-inbox").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, File(tmpDir, "store"))
            store.addConnection(
                InstallationConnection(
                    id = "org-sec",
                    connId = "c_sec",
                    kind = InstallationConnection.Kind.ORGANISATION,
                    displayName = "Security Corp",
                    serverOriginOrRelayUrl = "https://sec.lumenbox.example",
                )
            )

            val (signer, serverVerifyPubKey) = JcaP256StepUpSigner.generate("key_hw_p256_1")
            val recordedRequests = mutableListOf<TransportRequest>()
            val bodies = mutableListOf<JsonObject>()
            var lastWireSecretBodySnapshot: ByteArray? = null
            var isOnline = true

            val inbox = listOf(
                approvalItem(id = "approval:apr_high", approvalId = "apr_high", title = "Execute terraform apply", description = "terraform apply in prod", action = "terraform"),
                approvalItem(id = "approval:apr_low", approvalId = "apr_low", title = "Read README.md", description = "read README.md", action = "read_file", stepUpRequired = false, scopes = listOf("once")),
                secretItem(id = "secret:STRIPE_WEBHOOK_SECRET", name = "STRIPE_WEBHOOK_SECRET", title = "Nova asks for a secret: STRIPE_WEBHOOK_SECRET"),
                outboxItem(id = "outbox:out_1", title = "Nova: message to #team", target = "#team", body = "2.3 is out"),
                questionItem(id = "question:q_1", title = "Which region?", options = listOf("ap-east-1", "eu-central-1")),
                closeProposalItem(id = "close-proposal:cls_1", workId = "wrk_10", title = "All tests passed"),
                otherItem(id = "exception:exc_1", kind = "exception", title = "Docker rate limit hit", actions = listOf("put-off", "stop")).copy(workId = "wrk_11", decision = true),
                otherItem(id = "oth_1", kind = "future_2028_gate", title = "Approve multi-cluster federation", actions = listOf("open-on-page")),
            )

            val transport = ApiTransport { req ->
                recordedRequests.add(req)
                req.body?.let { bodies.add(LumenBoxJson.default.parseToJsonElement(it.toString(StandardCharsets.UTF_8)).jsonObject) }
                when {
                    req.method == "GET" && req.path.startsWith("/api/v1/inbox") -> {
                        if (req.headers["If-None-Match"] == "\"etag-inbox-v1\"") {
                            TransportResponse(304, mapOf("etag" to "\"etag-inbox-v1\""))
                        } else {
                            val body = LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(items = inbox))
                            TransportResponse(200, mapOf("etag" to "\"etag-inbox-v1\""), body.toByteArray(StandardCharsets.UTF_8))
                        }
                    }
                    req.method == "POST" && req.path == "/api/v1/inbox/secret%3ASTRIPE_WEBHOOK_SECRET/answer" -> {
                        lastWireSecretBodySnapshot = req.body!!.copyOf()
                        TransportResponse(200, emptyMap(), ack("secret:STRIPE_WEBHOOK_SECRET", "saved"))
                    }
                    req.method == "POST" && req.path == "/api/v1/approvals/apr_high" -> TransportResponse(200, emptyMap(), ack("apr_high", "allowed"))
                    req.method == "POST" -> TransportResponse(200, emptyMap(), ack("x", "answered"))
                    else -> TransportResponse(404)
                }
            }

            var userCancelsBiometrics = false
            var decisionLanguage = "zh-CN"
            val coordinator = NeedsYouInboxCoordinator(
                connectionId = "org-sec",
                store = store,
                transportProvider = { if (isOnline) transport else null },
                stepUpAuthenticator = { challenge, _ ->
                    if (userCancelsBiometrics) {
                        throw StepUpCancelledException("User pressed cancel on BiometricPrompt")
                    }
                    signer.sign(challenge)
                },
                clockEpochSeconds = { 1_795_800_123L },
                deviceIdProvider = { deviceId },
                decisionLanguageTag = { decisionLanguage },
            )

            // 1. The inbox is read; a kind this client does not know is kept as itself, by its title.
            val items = coordinator.refreshInbox()
            assertEquals(8, items.size)
            assertEquals(8, store.findById("org-sec")!!.needsYouCount)
            assertTrue(items.last() is InboxDecisionItem.Other)
            assertEquals("Approve multi-cluster federation", (items.last() as InboxDecisionItem.Other).summary)
            assertEquals("future_2028_gate", (items.last() as InboxDecisionItem.Other).rawKind)
            assertTrue(items[6] is InboxDecisionItem.ExceptionRecovery)

            // A second read sends what it was given, and 304 leaves the cache as it is.
            assertEquals(8, coordinator.refreshInbox().size)
            assertTrue(recordedRequests.last().headers["If-None-Match"] == "\"etag-inbox-v1\"")

            val highRiskItem = items[0] as InboxDecisionItem.ToolApproval
            assertEquals("apr_high", highRiskItem.approvalId, "an approval is answered by the approval's id, not the inbox item's")

            // 2. Cancelling the unlock aborts BEFORE any request is made.
            val reqCountBeforeCancel = recordedRequests.size
            userCancelsBiometrics = true
            assertThrows(StepUpCancelledException::class.java) {
                kotlinx.coroutines.runBlocking {
                    coordinator.submitToolApproval(highRiskItem, ToolApprovalDecision.Allow(ApprovalGrantScope.ONCE))
                }
            }
            assertEquals(reqCountBeforeCancel, recordedRequests.size)

            // No key to sign with on a stepUpRequired item: refused, nothing sent.
            val noBiometricCoordinator = NeedsYouInboxCoordinator(
                connectionId = "org-sec",
                store = store,
                transportProvider = { transport },
                stepUpAuthenticator = null,
                deviceIdProvider = { deviceId },
            )
            val noAuthenticator = runCatching {
                kotlinx.coroutines.runBlocking {
                    noBiometricCoordinator.submitToolApproval(highRiskItem, ToolApprovalDecision.Allow(ApprovalGrantScope.SESSION))
                }
            }.exceptionOrNull()
            assertTrue(
                noAuthenticator is StepUpAuthenticationException &&
                    noAuthenticator.problem == StepUpProblem.AUTHENTICATOR_UNAVAILABLE,
                "no authenticator wired: the reason says so, not a sentence",
            )
            assertEquals(reqCountBeforeCancel, recordedRequests.size)

            // Without the device's credential id there is no text to sign.
            val noDeviceId = NeedsYouInboxCoordinator(
                connectionId = "org-sec",
                store = store,
                transportProvider = { transport },
                stepUpAuthenticator = { challenge, _ -> signer.sign(challenge) },
            )
            val noCredentialId = runCatching {
                kotlinx.coroutines.runBlocking {
                    noDeviceId.submitToolApproval(highRiskItem, ToolApprovalDecision.Allow(ApprovalGrantScope.ONCE))
                }
            }.exceptionOrNull()
            assertTrue(
                noCredentialId is StepUpAuthenticationException &&
                    noCredentialId.problem == StepUpProblem.DEVICE_CREDENTIAL_ID_MISSING,
                "no device credential id: the reason says so",
            )

            // 3. Allowing with the key's signature: `ApprovalDecision { decision, scope, stepUp }` to the approval's operation.
            userCancelsBiometrics = false
            assertTrue(coordinator.submitToolApproval(highRiskItem, ToolApprovalDecision.Allow(ApprovalGrantScope.ONCE)))
            assertEquals(7, store.findById("org-sec")!!.needsYouCount)
            val allowed = recordedRequests.last()
            assertEquals("/api/v1/approvals/apr_high", allowed.path)
            val allowBody = bodies.last()
            assertEquals(setOf("decision", "scope", "stepUp"), allowBody.keys, "nothing else is sent: the server refuses what it does not name")
            assertEquals("allow", allowBody["decision"].toString().trim('"'))
            assertEquals("once", allowBody["scope"].toString().trim('"'))
            val proof = LumenBoxJson.default.decodeFromString(
                com.lumenopen.lumenbox.generated.models.StepUpProof.serializer(),
                allowBody["stepUp"].toString(),
            )
            assertEquals("key_hw_p256_1", proof.keyId)
            // What the server checks: the registered key's signature over its own text for this device, approval and answer.
            assertTrue(
                StepUpVerifier.verify(
                    serverVerifyPubKey,
                    StepUpChallenge(deviceId = deviceId, itemId = "apr_high", decision = "allow:once"),
                    StepUpProof(proof.keyId, proof.signature),
                ),
            )
            assertFalse(StepUpVerifier.verify(serverVerifyPubKey, StepUpChallenge(deviceId = "dev_other", itemId = "apr_high", decision = "allow:once"), StepUpProof(proof.keyId, proof.signature)))

            // Refusing carries no proof: refusing has no effect to guard.
            coordinator.submitToolApproval(items[1] as InboxDecisionItem.ToolApproval, ToolApprovalDecision.Deny("Not now"))
            assertEquals("/api/v1/approvals/apr_low", recordedRequests.last().path)
            assertEquals(setOf("decision", "reason"), bodies.last().keys)

            // Only what the item offers: this one may be allowed once only.
            val before = recordedRequests.size
            val onlyOnce = runCatching {
                kotlinx.coroutines.runBlocking {
                    coordinator.submitToolApproval(items[1] as InboxDecisionItem.ToolApproval, ToolApprovalDecision.Allow(ApprovalGrantScope.SESSION))
                }
            }.exceptionOrNull()
            assertTrue(
                onlyOnce is InboxRefusedException && onlyOnce.reason == InboxRefusal.ONLY_ONCE,
                "a session grant on a once-only approval is refused by reason",
            )
            assertEquals(before, recordedRequests.size)

            // 4. A secret goes straight to the vault, and the proof covers the value itself.
            val secretItem = items[2] as InboxDecisionItem.SecretPrompt
            isOnline = false
            val offlineSecret = "whsec_do_not_persist_offline".toCharArray()
            val offline = runCatching {
                kotlinx.coroutines.runBlocking {
                    coordinator.submitSecretDirectToVault(secretItem, offlineSecret)
                }
            }.exceptionOrNull()
            assertTrue(
                offline is InboxRefusedException && offline.reason == InboxRefusal.SECRET_OFFLINE,
                "offline secret saving is refused by reason, nothing cached",
            )
            assertTrue(offlineSecret.all { it == '\u0000' }, "Secret chars must be zeroed even on offline failure")
            assertEquals(0, store.openOfflineStore("org-sec").pendingOutboundCount())

            isOnline = true
            val liveSecret = "whsec_live_vault_only_999".toCharArray()
            coordinator.submitSecretDirectToVault(secretItem, liveSecret)
            assertTrue(liveSecret.all { it == '\u0000' }, "Secret chars must be zeroed immediately after vault send")
            val secretPost = recordedRequests.last()
            assertEquals("/api/v1/inbox/secret%3ASTRIPE_WEBHOOK_SECRET/answer", secretPost.path, "an id is written into the path encoded, as the server's own tests write it")
            assertTrue(secretPost.body!!.all { it == 0.toByte() }, "Client request buffer must also be zeroed in finally")
            val parsedSecretReq = LumenBoxJson.default.decodeFromString(
                InboxAnswer.serializer(),
                String(lastWireSecretBodySnapshot!!, StandardCharsets.UTF_8),
            )
            assertEquals("save", parsedSecretReq.action)
            assertEquals("whsec_live_vault_only_999", parsedSecretReq.value)
            assertEquals(setOf("action", "value", "stepUp"), bodies.last().keys)
            val secretProof = StepUpProof(parsedSecretReq.stepUp!!.keyId, parsedSecretReq.stepUp!!.signature)
            assertTrue(
                StepUpVerifier.verify(
                    serverVerifyPubKey,
                    StepUpChallenge(deviceId = deviceId, itemId = "secret:STRIPE_WEBHOOK_SECRET", decision = "save", detail = StepUpChallenge.wordsDigest("whsec_live_vault_only_999")),
                    secretProof,
                ),
                "a planted value is an effect: the proof covers the value",
            )
            assertFalse(
                StepUpVerifier.verify(
                    serverVerifyPubKey,
                    StepUpChallenge(deviceId = deviceId, itemId = "secret:STRIPE_WEBHOOK_SECRET", decision = "save", detail = StepUpChallenge.wordsDigest("another value")),
                    secretProof,
                ),
            )
            assertEquals(0, store.openOfflineStore("org-sec").pendingOutboundCount())

            // 5. The other answers wait for the network, then go once each under the key they were given.
            val question = items[4] as InboxDecisionItem.Question
            val draft = items[3] as InboxDecisionItem.OutboxDraft
            val requestsBeforeInvalidRejection = recordedRequests.size
            val blank = InboxRefusal.REJECTION_REASON_REQUIRED
            val tooLong = InboxRefusal.REJECTION_REASON_TOO_LONG
            val overLimit = "🚀".repeat(1_001)
            for ((online, reason, expected) in listOf(
                Triple(true, null, blank),
                Triple(true, " \t\n", blank),
                Triple(false, " \t\n", blank),
                Triple(true, overLimit, tooLong),
                Triple(false, overLimit, tooLong),
            )) {
                isOnline = online
                val refused = assertThrows(InboxRefusedException::class.java) {
                    kotlinx.coroutines.runBlocking {
                        coordinator.decideOutboxDraft(draft, approveSend = false, rejectionReason = reason)
                    }
                }
                assertEquals(expected, refused.reason)
                assertEquals(requestsBeforeInvalidRejection, recordedRequests.size)
                assertEquals(0, store.openOfflineStore("org-sec").pendingOutboundCount())
                assertTrue(kotlinx.coroutines.runBlocking { coordinator.readCachedItems() }.any { it.id == draft.id })
            }
            isOnline = false
            coordinator.answerQuestion(question, "ap-east-1")
            assertFalse(coordinator.decideOutboxDraft(draft, approveSend = true))
            coordinator.resolveWorkItem("close-proposal:cls_1", "wrk_10", WorkResolutionKind.COUNT_AS_DONE)
            coordinator.resolveWorkItem("exception:exc_1", "wrk_11", WorkResolutionKind.PUT_OFF, until = "2026-11-29T09:00:00Z")
            assertEquals(4, store.openOfflineStore("org-sec").pendingOutboundCount())
            // An action the item does not offer is not sent at all.
            assertThrows(IllegalArgumentException::class.java) {
                kotlinx.coroutines.runBlocking { coordinator.answerQuestion(question, "  ") }
            }

            isOnline = true
            val sentBefore = recordedRequests.size
            val flushed = coordinator.flushPendingDecisions()
            assertEquals(4, flushed)
            assertEquals(0, store.openOfflineStore("org-sec").pendingOutboundCount())
            val sent = recordedRequests.drop(sentBefore)
            assertEquals(
                listOf("/api/v1/inbox/question%3Aq_1/answer", "/api/v1/inbox/outbox%3Aout_1/answer", "/api/v1/work/wrk_10/decisions", "/api/v1/work/wrk_11/decisions"),
                sent.map { it.path },
            )
            assertTrue(sent.all { !it.idempotencyKey.isNullOrBlank() && it.idempotencyKey.length in 8..128 })
            assertEquals("zh-CN", sent[1].headers["Accept-Language"])
            assertTrue(sent.map { it.idempotencyKey }.toSet().size == 4)

            val answer = LumenBoxJson.default.decodeFromString(InboxAnswer.serializer(), sent[0].body!!.toString(StandardCharsets.UTF_8))
            assertEquals("answer", answer.action)
            assertEquals("ap-east-1", answer.text)
            assertNull(answer.stepUp)

            // Approving a draft sends something outside the box: stepped up over `approve`.
            val approve = LumenBoxJson.default.decodeFromString(InboxAnswer.serializer(), sent[1].body!!.toString(StandardCharsets.UTF_8))
            assertEquals("approve", approve.action)
            assertTrue(StepUpVerifier.verify(serverVerifyPubKey, StepUpChallenge(deviceId, "outbox:out_1", "approve"), StepUpProof(approve.stepUp!!.keyId, approve.stepUp!!.signature)))

            assertEquals("done", LumenBoxJson.default.decodeFromString(WorkDecision.serializer(), sent[2].body!!.toString(StandardCharsets.UTF_8)).decision)
            val putOff = LumenBoxJson.default.decodeFromString(WorkDecision.serializer(), sent[3].body!!.toString(StandardCharsets.UTF_8))
            assertEquals("put-off", putOff.decision)
            assertEquals(OffsetDateTime.parse("2026-11-29T09:00:00Z"), putOff.until)

            // 6. Rejecting a draft needs a reason and no proof; editing one is stepped up over the new words.
            decisionLanguage = "en-US"
            coordinator.decideOutboxDraft(draft, approveSend = false, rejectionReason = "  Not this week  ")
            assertEquals("en-US", recordedRequests.last().headers["Accept-Language"])
            assertEquals(setOf("action", "reason"), bodies.last().keys)
            assertEquals("reject", bodies.last()["action"].toString().trim('"'))
            assertNull(LumenBoxJson.default.decodeFromString(InboxAnswer.serializer(), recordedRequests.last().body!!.toString(StandardCharsets.UTF_8)).stepUp)
            assertEquals("Not this week", LumenBoxJson.default.decodeFromString(InboxAnswer.serializer(), recordedRequests.last().body!!.toString(StandardCharsets.UTF_8)).reason)

            val atLimit = "🚀".repeat(1_000)
            assertTrue(coordinator.decideOutboxDraft(draft, approveSend = false, rejectionReason = " $atLimit "))
            val boundary = LumenBoxJson.default.decodeFromString(InboxAnswer.serializer(), recordedRequests.last().body!!.toString(StandardCharsets.UTF_8))
            assertEquals(atLimit, boundary.reason)

            coordinator.editOutboxDraft(draft, "2.3.1 is out instead")
            val edit = LumenBoxJson.default.decodeFromString(InboxAnswer.serializer(), recordedRequests.last().body!!.toString(StandardCharsets.UTF_8))
            assertEquals("edit", edit.action)
            assertEquals("2.3.1 is out instead", edit.body)
            assertTrue(
                StepUpVerifier.verify(
                    serverVerifyPubKey,
                    StepUpChallenge(deviceId, "outbox:out_1", "edit", StepUpChallenge.wordsDigest("2.3.1 is out instead")),
                    StepUpProof(edit.stepUp!!.keyId, edit.stepUp!!.signature),
                ),
            )
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
