package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.LocalFormats
import com.lumenopen.lumenbox.app.ui.WorkDetailDialog
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.app.ui.RoutineLightManagementSection
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class WorkspaceActionsOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val files = TemporaryFolder()

    @Test
    fun remoteCompletionReplacesAnAlreadyOpenWaitingDetail() {
        val store = InstallationStore(InMemoryKeyStoreVault(), files.newFolder())
        store.addConnection(InstallationConnection(
            id = "fixture", connId = "test-device", kind = InstallationConnection.Kind.ORGANISATION,
            displayName = "Test", serverOriginOrRelayUrl = "https://test.example.invalid",
        ))
        val time = "2026-12-01T12:00:00Z"
        val waiting = java.util.concurrent.atomic.AtomicBoolean(true)
        val transport = ApiTransport { request ->
            val state = if (waiting.get()) "blocked" else "done"
            val body = when (request.path) {
                "/api/v1/work/w" -> """
                    {"id":"w","title":"Review","topLevelId":"w","state":"$state","summary":"stage: $state",
                     "createdAt":"$time","updatedAt":"$time","waitsOnMe":${waiting.get()},"deliverableIds":[]}
                """
                "/api/v1/changes?since=0" -> """
                    {"items":[{"seq":1,"at":"$time","type":"work","id":"w","op":"upsert"}],
                     "durableSeq":1,"hasMore":false,"reset":false}
                """
                else -> """{"items":[]}"""
            }
            TransportResponse(200, body = body.encodeToByteArray())
        }
        val coordinator = ConversationAndBoardCoordinator("fixture", store, { transport })
        compose.runOnUiThread {
            compose.activity.setContent {
                WorkDetailDialog(
                    workId = "w", coordinator = coordinator, inboxCoordinator = null, isOnline = true,
                    resolveDeliverablePreview = { _, _ -> null }, inboxItems = emptyList(),
                    onOpenConversation = {}, onOpenWork = {}, onInboxItemsChanged = {}, onWorkChanged = {}, onDismiss = {},
                )
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("stage: blocked").fetchSemanticsNodes().isNotEmpty() }
        waiting.set(false)
        kotlinx.coroutines.runBlocking { coordinator.syncDurableChanges() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("stage: done").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("stage: blocked").assertDoesNotExist()
    }

    @Test
    fun hostPauseShowsReasonAndLastWindowBeforeOpeningHistoryAndResuming() {
        val store = InstallationStore(InMemoryKeyStoreVault(), files.newFolder())
        store.addConnection(InstallationConnection(
            id = "fixture", connId = "test-device", kind = InstallationConnection.Kind.ORGANISATION,
            displayName = "Test", serverOriginOrRelayUrl = "https://test.example.invalid",
        ))
        val time = "2026-12-01T12:00:00Z"
        val routine = """"id":"check","name":"Daily check","schedule":"@daily","lastRunAt":"$time""""
        val requests = CopyOnWriteArrayList<String>()
        val transport = ApiTransport { request ->
            val body = when (request.path) {
                "/api/v1/routines" ->
                    """{"items":[{$routine,"enabled":false,"hold":{"at":"$time","by":"host","code":"failures","reason":"Three failures"}}]}"""
                "/api/v1/routines/check/runs" ->
                    """{"routineId":"check","items":[{"startedAt":"$time","outcome":"failed","reason":"Timeout","conversationId":"chat"}],"failures":3,"doneMeans":"Ended"}"""
                "/api/v1/conversations/chat/messages" -> {
                    check(request.method == "GET")
                    """{"items":[{"id":"m1","conversationId":"chat","kind":"agent","routineId":"check","text":"Stored result"}]}"""
                }
                "/api/v1/routines/check" -> {
                    check(request.method == "PATCH")
                    requests += request.body!!.decodeToString()
                    """{$routine,"enabled":true}"""
                }
                else -> error(request.path)
            }
            TransportResponse(200, body = body.toByteArray())
        }
        val workspace = NeedsYouInboxCoordinator("fixture", store, { transport }).workspace
        val coordinator = LightManagementCoordinator("fixture", store, { transport })
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        RoutineLightManagementSection(
                            workspace = workspace, focusId = null, openChat = {},
                            connectionId = "fixture", coordinator = coordinator, isOnline = true,
                        )
                    }
                }
            }
        }
        fun text(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Daily check").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Three failures", substring = true).performScrollTo().assertIsDisplayed()
        val local = LocalFormats.conversationMoment(compose.activity, time)
        compose.onNodeWithText(compose.activity.getString(R.string.parity_paused_at, local)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.parity_last_run, local)).performScrollTo().assertIsDisplayed()
        text(R.string.parity_history).performScrollTo().performClick()
        compose.onNodeWithText("Timeout").assertIsDisplayed()
        text(R.string.parity_open_chat).performScrollTo().performClick()
        text(R.string.parity_transcript).assertIsDisplayed()
        compose.onNodeWithText("Stored result").assertIsDisplayed()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onAllNodesWithText(compose.activity.getString(R.string.shell_close)).onLast().performClick()
        compose.onNodeWithText("Timeout").assertIsDisplayed()
        text(R.string.shell_close).performClick()
        val resume = compose.activity.getString(R.string.parity_resume_run)
        val description = compose.activity.getString(R.string.parity_routine_control, resume, "Daily check")
        compose.onNodeWithContentDescription(description).assertIsOff().performScrollTo().performClick()
        compose.waitUntil(10_000) { requests.isNotEmpty() }
        assertEquals(listOf("""{"enabled":true}"""), requests.toList())
        compose.onNode(isToggleable()).assertIsOn()
        compose.onNodeWithText("Three failures", substring = true).assertDoesNotExist()
    }
}
