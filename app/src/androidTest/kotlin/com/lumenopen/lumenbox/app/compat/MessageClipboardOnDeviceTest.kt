package com.lumenopen.lumenbox.app.compat

import android.content.ClipboardManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.MainActivity
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.ui.copyMessageOnLongPress
import com.lumenopen.lumenbox.app.ui.copyTextToClipboard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessageClipboardOnDeviceTest {
    @Test
    fun accessibilityActionCopiesTheEntireMessage() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val message = "First line\n\n**第二行**"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent { Text(message, Modifier.copyMessageOnLongPress(message)) }
            }
            val label = instrumentation.targetContext.getString(R.string.conversation_copy_message)
            val automation = instrumentation.uiAutomation
            val deadline = SystemClock.uptimeMillis() + 5_000
            var action: Pair<AccessibilityNodeInfo, Int>? = null
            while (action == null && SystemClock.uptimeMillis() < deadline) {
                action = automation.rootInActiveWindow?.findAction(label)
                if (action == null) SystemClock.sleep(50)
            }
            val (node, id) = checkNotNull(action) { "Message exposes no Copy message action" }
            assertTrue(node.performAction(id))
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                val clipboard = activity.getSystemService(ClipboardManager::class.java)
                assertEquals(message, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            }
        }
    }

    private fun AccessibilityNodeInfo.findAction(label: String): Pair<AccessibilityNodeInfo, Int>? {
        actionList.firstOrNull { it.label?.toString() == label }?.let { return this to it.id }
        for (index in 0 until childCount) {
            getChild(index)?.findAction(label)?.let { return it }
        }
        return null
    }

    @Test
    fun copiesTheEntireMessageWithoutDroppingMarkdownOrNewlines() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            var focused = false
            repeat(20) {
                if (!focused) {
                    instrumentation.waitForIdleSync()
                    scenario.onActivity { focused = it.hasWindowFocus() }
                    if (!focused) Thread.sleep(100)
                }
            }
            assertTrue("Clipboard access requires a focused activity", focused)
            scenario.onActivity { activity ->
                val message = "第一行 👋\n\n**Second line**\n`val n = 1`"
                val clipboard = activity.getSystemService(ClipboardManager::class.java)
                copyTextToClipboard(activity, message)
                assertEquals(message, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            }
        }
    }
}
