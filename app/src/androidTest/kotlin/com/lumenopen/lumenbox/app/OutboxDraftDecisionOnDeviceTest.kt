package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.ConversationNeedDock
import com.lumenopen.lumenbox.app.ui.NeedsYouInboxSection
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.StepUpProof
import com.lumenopen.lumenbox.generated.models.InboxAnswer
import com.lumenopen.lumenbox.inbox.NeedDockLayout
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OutboxDraftDecisionOnDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun rejectFromNeedsYou() = exercise(inDock = false, reject = true)

    @Test
    fun rejectFromConversationDock() = exercise(inDock = true, reject = true)

    @Test
    fun approveFromNeedsYou() = exercise(inDock = false, reject = false)

    @Test
    fun approveFromConversationDock() = exercise(inDock = true, reject = false)

    private fun exercise(inDock: Boolean, reject: Boolean) {
        val root = Files.createTempDirectory(compose.activity.cacheDir.toPath(), "draft-decision").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), root)
            store.addConnection(
                InstallationConnection("org", "conn", InstallationConnection.Kind.ORGANISATION,
                    "Example", "https://lumenbox.example"),
            )
            val draftId = "outbox:fixture"
            val requests = CopyOnWriteArrayList<InboxAnswer>()
            val proofs = CopyOnWriteArrayList<String>()
            val coordinator = NeedsYouInboxCoordinator(
                connectionId = "org",
                store = store,
                transportProvider = {
                    ApiTransport { request ->
                        when (request.method) {
                            "GET" -> TransportResponse(
                                200,
                                emptyMap(),
                                """{"items":[{"id":"$draftId","kind":"outbox","title":"Release update",
                                   "detail":"","decision":true,"actions":["approve","reject"],
                                   "stepUpRequired":true,"agentId":"agent","conversationId":"conversation",
                                   "draft":{"kind":"message","target":"#team","body":"The release is ready.","why":"Notify the team"}}]}"""
                                    .toByteArray(),
                            )
                            "POST" -> {
                                assertEquals("/api/v1/inbox/outbox%3Afixture/answer", request.path)
                                val answer = LumenBoxJson.default.decodeFromString(
                                    InboxAnswer.serializer(), request.body!!.decodeToString(),
                                )
                                requests += answer
                                val outcome = when (answer.action) {
                                    "approve" -> "approved"
                                    "reject" -> if (answer.reason.isNullOrBlank()) {
                                        return@ApiTransport TransportResponse(
                                            400, emptyMap(),
                                            """{"code":"inbox-answer-invalid","error":"A rejection has a reason."}""".toByteArray(),
                                        )
                                    } else "rejected"
                                    else -> error("Unexpected action: ${answer.action}")
                                }
                                TransportResponse(
                                    200,
                                    emptyMap(),
                                    """{"id":"$draftId","outcome":"$outcome","at":"2026-12-07T10:00:00Z"}""".toByteArray(),
                                )
                            }
                            else -> error("Unexpected method: ${request.method}")
                        }
                    }
                },
                deviceIdProvider = { "device" },
                stepUpAuthenticator = { challenge, _ ->
                    proofs += challenge.decision
                    StepUpProof("fixture-key", "fixture-signature")
                },
            )
            val items = mutableStateOf(runBlocking { coordinator.refreshInbox() })
            val keyboardUp = mutableStateOf(false)
            compose.runOnUiThread {
                compose.activity.setContent {
                    if (inDock) {
                        ConversationNeedDock(
                            item = items.value.singleOrNull(),
                            layout = NeedDockLayout.resolve(items.value.size, opened = true, keyboardUp = keyboardUp.value),
                            opened = true,
                            onOpenedChange = {},
                            isOnline = true,
                            coordinator = coordinator,
                            onItemsChanged = { items.value = it },
                            onSeeInNeedsYou = {},
                            onRequestKeyboardDown = {},
                        )
                    } else {
                        NeedsYouInboxSection(
                            items = items.value,
                            isOnline = true,
                            coordinator = coordinator,
                            onItemsChanged = { items.value = it },
                        )
                    }
                }
            }
            val card = compose.onNodeWithTag(if (inDock) "need-dock" else "inbox-row-$draftId")
            card.assertIsDisplayed()
            if (reject) {
                val open = button(R.string.inbox_refuse_sending)
                val confirm = button(R.string.inbox_refuse)
                val reason = compose.onNodeWithTag("outbox-rejection-reason")
                open.performClick()
                confirm.assertIsNotEnabled()
                reason.performTextInput("   ")
                confirm.assertIsNotEnabled()
                assertTrue(requests.isEmpty())
                reason.performTextInput("A reason to discard")
                confirm.assertIsEnabled()
                val atLimit = "🚀".repeat(1_000)
                reason.performTextReplacement(atLimit)
                reason.assertTextContains(atLimit)
                reason.performTextInput("x")
                reason.assertTextContains(atLimit)
                button(R.string.pairing_cancel).performClick()
                reason.assertDoesNotExist()
                card.assertIsDisplayed()
                assertTrue(requests.isEmpty())
                assertEquals(listOf(draftId), runBlocking { coordinator.readCachedItems() }.map { it.id })
                assertEquals(0, store.openOfflineStore("org").pendingOutboundCount())

                open.performClick()
                confirm.assertIsNotEnabled()
                reason.performTextInput("  Not ")
                if (inDock) {
                    compose.runOnIdle { keyboardUp.value = true }
                    compose.onNodeWithTag("need-dock-collapse").assertDoesNotExist()
                    reason.assertIsDisplayed()
                }
                reason.performTextInput("this week  ")
                confirm.performClick()
            } else {
                button(R.string.inbox_confirm_sending_step_up).performClick()
            }
            compose.waitUntil(timeoutMillis = 10_000) { items.value.isEmpty() }
            card.assertDoesNotExist()

            val answer = requests.single()
            if (reject) {
                assertEquals("reject", answer.action)
                assertEquals("Not this week", answer.reason)
                assertNull(answer.stepUp)
                assertTrue(proofs.isEmpty())
                if (!inDock) button(R.string.inbox_approval_confirmed).assertDoesNotExist()
            } else {
                assertEquals("approve", answer.action)
                assertNull(answer.reason)
                assertEquals("fixture-key", answer.stepUp?.keyId)
                assertEquals(listOf("approve"), proofs)
                if (!inDock) button(R.string.inbox_approval_confirmed).assertIsDisplayed()
            }
            assertNull(answer.body)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun button(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
}
