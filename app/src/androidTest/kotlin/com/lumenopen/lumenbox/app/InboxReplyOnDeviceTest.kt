package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.NeedsYouInboxSection
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InboxReplyOnDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun reviewResendAndDiscardRemoveTheRightRow() {
        val root = File(compose.activity.cacheDir, "reply-inbox-test").also { it.deleteRecursively() }
        val store = InstallationStore(InMemoryKeyStoreVault(), root)
        store.addConnection(
            InstallationConnection("org", "conn", InstallationConnection.Kind.ORGANISATION,
                "Example", "https://lumenbox.example"),
        )
        val resend = "undeliverable:reply:one"
        val discard = "undeliverable:reply:two"
        val previewText = "An example private reply"
        fun row(id: String) = """{"id":"$id","kind":"undeliverable","title":"$id","detail":"Needs review",
            "decision":true,"actions":["read-reply","resend-reply","discard-reply"],"stepUpRequired":false}"""
        fun response(json: String) = TransportResponse(200, emptyMap(), json.toByteArray())
        val submits = mutableListOf<Pair<String, String>>()
        val waiting = mutableSetOf(resend, discard)
        var previewConnectionLost = true
        val transport = ApiTransport { request ->
            if (request.path.substringBefore('?') == "/api/v1/inbox") {
                response("""{"items":[${waiting.joinToString(transform = ::row)}]}""")
            } else {
                val id = if (request.path.contains("one")) resend else discard
                val expectedPath = "/api/v1/inbox/${id.replace(":", "%3A")}/reply"
                assertEquals(expectedPath, request.path)
                val at = "2026-12-07T10:00:00Z"
                if (request.method == "GET") {
                    if (previewConnectionLost) {
                        previewConnectionLost = false
                        throw IOException()
                    }
                    val token = if (id == resend && submits.isNotEmpty()) "updated-$id" else "preview-$id"
                    response("""{"id":"$id","destination":"test:chat","at":"$at","content":"$previewText",
                        "fate":"unknown","canResend":true,"canDiscard":true,"recoveryToken":"$token"}""")
                } else {
                    val action = if (id == resend) "resend" else "discard"
                    val body = request.body!!.decodeToString()
                    assertTrue(body.contains("\"action\":\"$action\""))
                    assertTrue(body.contains("\"recoveryToken\":\"preview-$id\""))
                    assertFalse(body.contains(previewText))
                    submits += id to checkNotNull(request.idempotencyKey)
                    if (submits.size == 1) throw IOException()
                    waiting.remove(id)
                    val outcome = if (id == resend) "sent" else "discarded"
                    response("""{"id":"$id","outcome":"$outcome","at":"$at"}""")
                }
            }
        }
        val coordinator = NeedsYouInboxCoordinator("org", store, transportProvider = { transport })
        val items = mutableStateOf(runBlocking { coordinator.refreshInbox() })
        val online = mutableStateOf(false)
        compose.runOnUiThread {
            compose.activity.setContent {
                NeedsYouInboxSection(
                    items = items.value,
                    isOnline = online.value,
                    coordinator = coordinator,
                    onItemsChanged = { items.value = it },
                )
            }
        }
        fun button(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
        fun open(id: String) {
            compose.onNode(hasText(compose.activity.getString(R.string.inbox_reply_review)) and hasAnyAncestor(hasTestTag("inbox-row-$id")))
                .performClick()
        }
        open(resend)
        button(R.string.inbox_reply_offline).assertIsDisplayed()
        compose.onNodeWithText(previewText).assertDoesNotExist()
        compose.runOnIdle { online.value = true }
        button(R.string.inbox_reply_offline).assertIsDisplayed()
        compose.onNodeWithText(previewText).assertDoesNotExist()
        button(R.string.inbox_reply_reload).performClick()
        compose.onNodeWithText(previewText).assertIsDisplayed()
        button(R.string.inbox_reply_resend).performClick()
        button(R.string.inbox_reply_retry_action).assertIsDisplayed()
        button(R.string.inbox_reply_close).performClick()
        open(resend)
        compose.onNodeWithText(previewText).assertIsDisplayed()
        button(R.string.inbox_reply_resend).assertDoesNotExist()
        button(R.string.inbox_reply_discard).assertDoesNotExist()
        button(R.string.inbox_reply_retry_action).performClick()
        compose.onNodeWithTag("inbox-row-$resend").assertDoesNotExist()
        open(discard)
        compose.onNodeWithText(previewText).assertIsDisplayed()
        button(R.string.inbox_reply_discard).performClick()
        compose.onNodeWithTag("inbox-row-$discard").assertDoesNotExist()
        assertEquals(listOf(resend, resend, discard), submits.map { it.first })
        assertEquals(submits[0].second, submits[1].second)
        assertTrue(submits[1].second != submits[2].second)
        assertTrue(runBlocking { coordinator.readCachedItems() }.isEmpty())
        assertEquals(0, store.openOfflineStore("org").pendingOutboundCount())
    }
}
