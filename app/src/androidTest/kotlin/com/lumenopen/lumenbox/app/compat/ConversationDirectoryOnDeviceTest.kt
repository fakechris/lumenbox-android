package com.lumenopen.lumenbox.app.compat

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.MainActivity
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.ui.ConversationDirectoryScreen
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.conversation.UndeliveredConversation
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationDirectoryOnDeviceTest {
    @Test
    fun rejectedCreationShowsDraftActionsAboveExistingHistory() {
        val drafts = mutableStateOf(emptyList<UndeliveredConversation>())
        val existing = List(20) {
            ConversationSummary("conversation-$it", "History $it", "agent", updatedAt = "2026-01-01")
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    ConversationDirectoryScreen(
                        conversations = existing,
                        isHostReachable = true,
                        pendingPromptCount = drafts.value.size,
                        durableSeq = 0,
                        feedback = if (drafts.value.isEmpty()) null else activity.getString(R.string.conversation_create_failed_draft),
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
            scenario.onActivity {
                drafts.value = listOf(UndeliveredConversation("draft", "Rejected creation draft"))
            }
            assertVisible("Rejected creation draft")
            val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
            assertVisible(resources.getString(R.string.organisation_discovery_retry))
            assertVisible(resources.getString(R.string.conversation_delete))
        }
    }

    private fun assertVisible(label: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        // A loaded emulator on CI takes longer to lay the row out and to tell accessibility about it
        // than an idle one does; five seconds was not always enough there, and the row did come.
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (automation.rootInActiveWindow?.hasVisibleText(label) == true) return
            SystemClock.sleep(50)
        }
        assertTrue("Expected visible text: $label", false)
    }

    private fun AccessibilityNodeInfo.hasVisibleText(label: String): Boolean =
        (isVisibleToUser && text?.toString() == label) ||
            (0 until childCount).any { getChild(it)?.hasVisibleText(label) == true }
}
