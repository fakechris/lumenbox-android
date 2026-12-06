package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.ConversationNeedDock
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.DecisionAck
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.generated.models.InboxQuestion
import com.lumenopen.lumenbox.inbox.NeedDock
import com.lumenopen.lumenbox.inbox.NeedDockLayout
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.OffsetDateTime

/**
 * A conversation's need dock (INV-2761) on a device: what waits in the conversation stands above the
 * composer, and once it is answered from the card it is gone. The coordinator is the real one, over
 * a transport that answers as the contract says; the items come from `GET /api/v1/inbox`. Nothing
 * here reads a word of the interface in any one language — the item's own words and test tags only.
 */
@RunWith(AndroidJUnit4::class)
class NeedDockOnDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun theDockStandsAboveTheComposerAndIsGoneOnceAnswered() {
        val tmpDir = Files.createTempDirectory("lumenbox-need-dock").toFile()
        val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
        store.addConnection(
            InstallationConnection(
                id = "org-dock",
                connId = "c_dock",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Dock Corp",
                serverOriginOrRelayUrl = "https://dock.lumenbox.example",
            ),
        )
        val inbox = listOf(
            InboxItem(
                id = "question:q_1",
                kind = "question",
                title = "Which region?",
                detail = "One word is enough.",
                decision = true,
                actions = listOf("answer"),
                stepUpRequired = false,
                agentId = "agent-1",
                agentName = "Nova",
                conversationId = "conv-a",
                question = InboxQuestion(options = listOf("staging")),
            ),
        )
        val transport = ApiTransport { request ->
            when (request.method) {
                "GET" -> TransportResponse(
                    200,
                    mapOf("etag" to "\"etag-need-dock\""),
                    LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(items = inbox))
                        .toByteArray(StandardCharsets.UTF_8),
                )
                "POST" -> TransportResponse(
                    200,
                    emptyMap(),
                    LumenBoxJson.default.encodeToString(
                        DecisionAck.serializer(),
                        DecisionAck(id = "question:q_1", outcome = "answered", at = OffsetDateTime.now()),
                    ).toByteArray(StandardCharsets.UTF_8),
                )
                else -> TransportResponse(404)
            }
        }
        val coordinator = NeedsYouInboxCoordinator(
            connectionId = "org-dock",
            store = store,
            transportProvider = { transport },
        )
        val items = runBlocking { coordinator.refreshInbox() }

        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                var current by remember { mutableStateOf(items) }
                var opened by remember { mutableStateOf(false) }
                val entries = NeedDock.entries("conv-a", "agent-1", current)
                Column {
                    ConversationNeedDock(
                        item = entries.firstOrNull(),
                        layout = NeedDockLayout.resolve(
                            waiting = entries.size,
                            opened = opened,
                            keyboardUp = false,
                            scrolling = false,
                        ),
                        opened = opened,
                        onOpenedChange = { opened = it },
                        isOnline = true,
                        coordinator = coordinator,
                        onItemsChanged = { current = it },
                        onSeeInNeedsYou = {},
                        onRequestKeyboardDown = {},
                    )
                    Text("composer")
                }
            }
        }
        composeRule.waitForIdle()

        // What waits in this conversation stands above the composer, folded.
        composeRule.onNodeWithTag("need-dock").assertIsDisplayed()
        composeRule.onNodeWithText("Which region?").assertIsDisplayed()
        composeRule.onNodeWithText("composer").assertIsDisplayed()

        // Opened, the card offers the question's own answers; one press answers it.
        composeRule.onNodeWithTag("need-dock-expand").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("staging").performClick()

        // Answered, nothing of this conversation waits: the dock is gone, the composer stays.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runBlocking { coordinator.readCachedItems() }.none { it.id == "question:q_1" }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("need-dock").assertDoesNotExist()
        composeRule.onNodeWithText("Which region?").assertDoesNotExist()
        composeRule.onNodeWithText("composer").assertIsDisplayed()
        assertTrue(runBlocking { coordinator.readCachedItems() }.isEmpty())
    }
}
