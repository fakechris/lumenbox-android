package com.lumenopen.lumenbox.app.compat

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.MainActivity
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.ui.ConversationDirectoryScreen
import com.lumenopen.lumenbox.app.ui.LocalFormats
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.conversation.UndeliveredConversation
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationDirectoryOnDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun rejectedCreationShowsDraftActionsAboveExistingHistory() {
        val drafts = mutableStateOf(emptyList<UndeliveredConversation>())
        val existing = List(20) {
            ConversationSummary("conversation-$it", "History $it", "agent", updatedAt = "2026-01-01")
        }
        compose.runOnUiThread {
            compose.activity.setContent {
                ConversationDirectoryScreen(
                    conversations = existing,
                    isHostReachable = true,
                    pendingPromptCount = drafts.value.size,
                    durableSeq = 0,
                    feedback = if (drafts.value.isEmpty()) null else compose.activity.getString(R.string.conversation_create_failed_draft),
                    load = ConversationLoad.Loaded,
                    canCreateConversation = true,
                    undeliveredConversations = drafts.value,
                    onUndeliveredAction = { _, _ -> },
                    onStartNewConversation = {},
                    onRefresh = {},
                    onOpenConversation = {},
                )
            }
        }
        assertVisible("History 0")
        compose.runOnIdle { drafts.value = listOf(UndeliveredConversation("draft", "Rejected creation draft")) }
        assertVisible("Rejected creation draft")
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        assertVisible(resources.getString(R.string.organisation_discovery_retry))
        assertVisible(resources.getString(R.string.conversation_delete))
    }

    @Test
    fun directoryRendersTheFormattedTimestampInsteadOfTheWireValue() {
        val time = "2026-12-01T09:00:00Z"
        val formatted = LocalFormats.conversationMoment(compose.activity, time)
        compose.runOnUiThread {
            compose.activity.setContent {
                ConversationDirectoryScreen(
                    conversations = listOf(ConversationSummary("one", "Conversation", "agent", updatedAt = time)),
                    isHostReachable = true,
                    pendingPromptCount = 0,
                    durableSeq = 0,
                    feedback = null,
                    load = ConversationLoad.Loaded,
                    canCreateConversation = false,
                    undeliveredConversations = emptyList(),
                    onUndeliveredAction = { _, _ -> },
                    onStartNewConversation = {},
                    onRefresh = {},
                    onOpenConversation = {},
                )
            }
        }
        assertVisible("agent · $formatted")
        compose.onAllNodesWithText("Conversation", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText(time, substring = true).assertDoesNotExist()
    }

    /**
     * A line of the directory is on screen. What is waited for is Compose's own tree of what it
     * laid out — not the tree the system's accessibility service holds for whichever window it
     * counts as active, which is another one whenever a system window is over this (`INV-2930`: on
     * CI's API 33 emulator the row did come, and was not seen there, two runs in five). A loaded
     * emulator takes longer to lay the row out than an idle one does.
     */
    private fun assertVisible(label: String) {
        compose.waitUntil(timeoutMillis = 20_000L) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(label)[0].assertIsDisplayed()
    }
}
