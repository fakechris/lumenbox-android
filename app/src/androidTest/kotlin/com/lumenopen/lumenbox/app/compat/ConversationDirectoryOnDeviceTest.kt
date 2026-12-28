package com.lumenopen.lumenbox.app.compat

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.MainActivity
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.ui.ConversationDirectoryScreen
import com.lumenopen.lumenbox.app.ui.LocalFormats
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.conversation.UndeliveredConversation
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationDirectoryOnDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun offlineDirectoryEnglish() = checkOfflineDirectory(Locale.ENGLISH)

    @Test
    fun offlineDirectoryChinese() = checkOfflineDirectory(Locale.SIMPLIFIED_CHINESE)

    private fun checkOfflineDirectory(locale: Locale) {
        val configuration = Configuration(compose.activity.resources.configuration).apply { setLocale(locale) }
        val localized = compose.activity.createConfigurationContext(configuration)
        val load = mutableStateOf(ConversationLoad.Offline)
        val rows = mutableStateOf(emptyList<ConversationSummary>())
        var opened = ""
        var retries = 0
        compose.runOnUiThread {
            compose.activity.setContent {
                CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides configuration) {
                    ConversationDirectoryScreen(
                        conversations = rows.value,
                        isHostReachable = load.value != ConversationLoad.Offline,
                        pendingPromptCount = 0,
                        durableSeq = 3,
                        feedback = null,
                        load = load.value,
                        canCreateConversation = false,
                        undeliveredConversations = emptyList(),
                        onUndeliveredAction = { _, _ -> },
                        onStartNewConversation = {},
                        onRefresh = { retries++ },
                        onOpenConversation = { opened = it },
                    )
                }
            }
        }
        fun absent(id: Int) = compose.onNodeWithText(localized.getString(id)).assertDoesNotExist()
        val retry = localized.getString(R.string.organisation_discovery_retry)
        assertVisible(localized.getString(R.string.conversation_directory_not_saved))
        absent(R.string.conversation_no_history)
        absent(R.string.conversation_offline_load)
        absent(R.string.organisation_discovery_retry)
        compose.runOnIdle {
            rows.value = listOf(
                ConversationSummary("one", "Ada", "a", agentName = "Ada"),
                ConversationSummary("two", "Grok", "Grok", kind = "chat"),
            )
        }
        assertVisible(localized.getString(R.string.conversation_directory_cached))
        absent(R.string.conversation_directory_not_saved)
        absent(R.string.conversation_offline_load)
        absent(R.string.organisation_discovery_retry)
        absent(R.string.conversation_sync)
        for (name in listOf("Ada", "Grok")) {
            compose.onAllNodesWithText(name, substring = true, useUnmergedTree = true).assertCountEquals(1)
        }
        assertVisible(localized.getString(R.string.conversation_kind_chat))
        compose.onNodeWithText("Ada").performClick()
        compose.runOnIdle {
            assertEquals("one", opened)
            load.value = ConversationLoad.Failed
        }
        assertVisible(localized.getString(R.string.conversation_load_failed))
        absent(R.string.conversation_directory_cached)
        absent(R.string.conversation_sync)
        compose.onNodeWithText(retry).performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            load.value = ConversationLoad.Loaded
        }
        assertVisible(localized.getString(R.string.conversation_sync))
        absent(R.string.organisation_discovery_retry)
        absent(R.string.conversation_load_failed)
    }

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
