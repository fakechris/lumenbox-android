package com.lumenopen.lumenbox.app

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.ConversationNeedDock
import com.lumenopen.lumenbox.app.ui.NeedsYouInboxSection
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.StepUpProof
import com.lumenopen.lumenbox.generated.models.InboxAnswer
import com.lumenopen.lumenbox.inbox.NeedDock
import com.lumenopen.lumenbox.inbox.NeedDockLayout
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.security.StepUpCancelledException
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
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

    @Test
    fun staleRejectFromNeedsYouShowsEnglishFeedbackAndRefreshesInbox() =
        exercise(inDock = false, reject = true, stale = true)

    @Test
    fun staleRejectFromConversationDockShowsChineseFeedbackAndRefreshesInbox() =
        exercise(inDock = true, reject = true, stale = true)

    @Test
    fun staleRejectShowsOneMessageWhenAnotherItemKeepsTheDockOpen() =
        exercise(inDock = true, reject = true, stale = true, keepDockOpen = true)

    @Test
    fun stepUpInvalidDraftApprovalShowsReSignInPromptAndKeepsDraftPending() =
        exerciseStepUpFailure(stepUpInvalid = true, isToolApproval = false)

    @Test
    fun stepUpCancelledDraftApprovalSendsNothingAndKeepsDraftPending() =
        exerciseStepUpFailure(stepUpInvalid = false, isToolApproval = false)

    @Test
    fun stepUpInvalidToolApprovalShowsReSignInPromptAndKeepsApprovalPending() =
        exerciseStepUpFailure(stepUpInvalid = true, isToolApproval = true)

    private fun exerciseStepUpFailure(stepUpInvalid: Boolean, isToolApproval: Boolean) {
        val root = Files.createTempDirectory(compose.activity.cacheDir.toPath(), "step-up-failure").toFile()
        try {
            val configuration = Configuration(compose.activity.resources.configuration).apply { setLocale(Locale.US) }
            val localized = compose.activity.createConfigurationContext(configuration)
            val store = InstallationStore(InMemoryKeyStoreVault(), root)
            store.addConnection(
                InstallationConnection("org", "conn", InstallationConnection.Kind.ORGANISATION,
                    "Example", "https://lumenbox.example"),
            )
            val itemId = if (isToolApproval) "approval:apr_stepup" else "outbox:fixture"
            val itemJson = if (isToolApproval) {
                """{"id":"$itemId","kind":"approval","title":"Run deploy","detail":"deploy to prod",
                    "decision":true,"actions":["allow","deny"],"stepUpRequired":true,
                    "agentId":"agent","conversationId":"conversation",
                    "approval":{"id":"apr_stepup","action":"run_deploy","description":"deploy to prod","requestedAt":"2026-12-17T08:00:00Z","scopes":["once"]}}"""
            } else {
                """{"id":"$itemId","kind":"outbox","title":"Release update","detail":"",
                    "decision":true,"actions":["approve","reject"],"stepUpRequired":true,
                    "agentId":"agent","conversationId":"conversation",
                    "draft":{"kind":"message","target":"#team","body":"The release is ready.","why":"Notify the team"}}"""
            }
            val recoveries = AtomicInteger()
            val posts = AtomicInteger()
            val coordinator = NeedsYouInboxCoordinator(
                connectionId = "org",
                store = store,
                transportProvider = {
                    ApiTransport { request ->
                        when (request.method) {
                            "GET" -> TransportResponse(200, emptyMap(), """{"items":[$itemJson]}""".toByteArray())
                            "POST" -> {
                                posts.incrementAndGet()
                                TransportResponse(
                                    403,
                                    emptyMap(),
                                    """{"code":"step-up-invalid","error":"设备步进签名验证失败"}""".toByteArray(),
                                )
                            }
                            else -> error("Unexpected method: ${request.method}")
                        }
                    }
                },
                deviceIdProvider = { "device" },
                stepUpAuthenticator = { _, _ ->
                    if (!stepUpInvalid) throw StepUpCancelledException("User cancelled PIN")
                    StepUpProof("com.lumenopen.lumenbox.stepup.cred.p256", "fixture-signature")
                },
            )
            val items = mutableStateOf(runBlocking { coordinator.refreshInbox() })
            compose.runOnUiThread {
                compose.activity.setContent {
                    CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides configuration) {
                        NeedsYouInboxSection(
                            approvalRecovery = com.lumenopen.lumenbox.app.ui.ApprovalRecovery(R.string.me_action_sign_in_again) {
                                recoveries.incrementAndGet()
                            },
                            items = items.value,
                            isOnline = true,
                            coordinator = coordinator,
                            onItemsChanged = { items.value = it },
                        )
                    }
                }
            }
            val card = compose.onNodeWithTag("inbox-row-$itemId")
            card.assertIsDisplayed()
            val actionButtonText = localized.getString(
                if (isToolApproval) R.string.inbox_allow_once_step_up else R.string.inbox_confirm_sending_step_up,
            )
            compose.onNodeWithText(actionButtonText).performClick()
            val expectedMessage = localized.getString(
                if (stepUpInvalid) R.string.inbox_draft_device_verification_failed else R.string.inbox_step_up_cancelled,
            )
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText(expectedMessage).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(expectedMessage).assertIsDisplayed()
            compose.onNodeWithText("step-up-invalid", substring = true).assertDoesNotExist()
            compose.onNodeWithText("设备步进签名验证失败", substring = true).assertDoesNotExist()
            card.assertIsDisplayed()
            if (stepUpInvalid) {
                compose.onNodeWithText(localized.getString(R.string.me_action_sign_in_again)).performClick()
                assertEquals(1, recoveries.get())
            }
            assertEquals(if (stepUpInvalid) 1 else 0, posts.get())
            assertEquals(listOf(itemId), runBlocking { coordinator.readCachedItems() }.map { it.id })
        } finally {
            root.deleteRecursively()
        }
    }

    private fun exercise(inDock: Boolean, reject: Boolean, stale: Boolean = false, keepDockOpen: Boolean = false) {
        val root = Files.createTempDirectory(compose.activity.cacheDir.toPath(), "draft-decision").toFile()
        try {
            val locale = when {
                keepDockOpen -> compose.activity.resources.configuration.locales[0]
                inDock && stale -> Locale.SIMPLIFIED_CHINESE
                else -> Locale.US
            }
            val configuration = Configuration(compose.activity.resources.configuration).apply { setLocale(locale) }
            val localized = compose.activity.createConfigurationContext(configuration)
            fun button(id: Int) = compose.onNodeWithText(localized.getString(id))
            fun dialogButton(id: Int) = compose.onNode(hasText(localized.getString(id)) or hasText(compose.activity.getString(id)))
            val store = InstallationStore(InMemoryKeyStoreVault(), root)
            store.addConnection(
                InstallationConnection("org", "conn", InstallationConnection.Kind.ORGANISATION,
                    "Example", "https://lumenbox.example"),
            )
            val draftId = "outbox:fixture"
            val otherId = "question:next"
            val otherItem = """{"id":"$otherId","kind":"question","title":"Another pending question",
                "detail":"","decision":true,"actions":["answer"],"stepUpRequired":false,
                "agentId":"agent","conversationId":"conversation","question":{"options":["Staging"]}}"""
            val draftItem = """{"id":"$draftId","kind":"outbox","title":"Release update",
                "detail":"","decision":true,"actions":["approve","reject"],
                "stepUpRequired":true,"agentId":"agent","conversationId":"conversation",
                "draft":{"kind":"message","target":"#team","body":"The release is ready.","why":"Notify the team"}}"""
            val remainingItems = if (keepDockOpen) listOf(otherItem) else emptyList()
            fun inboxPage(items: List<String>) = """{"items":[${items.joinToString(",")}]}""".toByteArray()
            val requests = CopyOnWriteArrayList<InboxAnswer>()
            val proofs = CopyOnWriteArrayList<String>()
            val inboxReads = AtomicInteger()
            val coordinator = NeedsYouInboxCoordinator(
                connectionId = "org",
                store = store,
                transportProvider = {
                    ApiTransport { request ->
                        when (request.method) {
                            "GET" -> if (inboxReads.incrementAndGet() > 1 && stale) {
                                TransportResponse(200, emptyMap(), inboxPage(remainingItems))
                            } else TransportResponse(
                                200,
                                emptyMap(),
                                inboxPage(listOf(draftItem) + remainingItems),
                            )
                            "POST" -> {
                                assertEquals("/api/v1/inbox/outbox%3Afixture/answer", request.path)
                                val answer = LumenBoxJson.default.decodeFromString(
                                    InboxAnswer.serializer(), request.body!!.decodeToString(),
                                )
                                requests += answer
                                if (stale) return@ApiTransport TransportResponse(
                                    404, emptyMap(),
                                    """{"code":"api-not-found","error":"HOST_ONLY_DETAIL"}""".toByteArray(),
                                )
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
            val goneCardFeedback = mutableStateOf<String?>(null)
            compose.runOnUiThread {
                compose.activity.setContent {
                    CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides configuration) {
                        if (inDock) {
                            Column {
                                goneCardFeedback.value?.let { Text(it) }
                                ConversationNeedDock(
                                    item = NeedDock.cardOf("conversation", "agent", items.value, draftId),
                                    layout = NeedDockLayout.resolve(items.value.size, opened = true, keyboardUp = keyboardUp.value),
                                    opened = true,
                                    onOpenedChange = {},
                                    isOnline = true,
                                    coordinator = coordinator,
                                    onItemsChanged = { items.value = it },
                                    onSeeInNeedsYou = {},
                                    onRequestKeyboardDown = {},
                                    onCardGoneFeedback = { goneCardFeedback.value = it },
                                )
                            }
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
            }
            val card = compose.onNodeWithTag(if (inDock) "need-dock" else "inbox-row-$draftId")
            card.assertIsDisplayed()
            if (reject) {
                val open = button(R.string.inbox_refuse_sending)
                val confirm = dialogButton(R.string.inbox_refuse)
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
                dialogButton(R.string.pairing_cancel).performClick()
                // The dialog disappears before the IME finishes resizing the underlying inbox.
                val decor = compose.activity.window.decorView
                compose.waitUntil(10_000) {
                    decor.hasWindowFocus() &&
                        ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime()) != true
                }
                reason.assertDoesNotExist()
                card.assertIsDisplayed()
                assertTrue(requests.isEmpty())
                val expectedIds = if (keepDockOpen) setOf(draftId, otherId) else setOf(draftId)
                assertEquals(expectedIds, runBlocking { coordinator.readCachedItems() }.map { it.id }.toSet())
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
            if (keepDockOpen) {
                compose.waitUntil(timeoutMillis = 10_000) { items.value.singleOrNull()?.id == otherId }
                compose.runOnIdle { keyboardUp.value = false }
                card.assertIsDisplayed()
                compose.onNodeWithTag("need-dock-collapse").assertIsDisplayed()
                compose.onAllNodesWithText(localized.getString(R.string.inbox_draft_already_handled)).assertCountEquals(1)
            } else {
                compose.waitUntil(timeoutMillis = 10_000) { items.value.isEmpty() }
                card.assertDoesNotExist()
            }

            if (stale) {
                assertEquals(2, inboxReads.get())
                assertEquals(0, store.openOfflineStore("org").pendingOutboundCount())
                button(R.string.inbox_draft_already_handled).assertIsDisplayed()
                compose.onNodeWithText("api-not-found", substring = true).assertDoesNotExist()
                compose.onNodeWithText("HOST_ONLY_DETAIL", substring = true).assertDoesNotExist()
            }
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
}
