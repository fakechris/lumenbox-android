package com.lumenopen.lumenbox.app.compat

import android.content.ClipboardManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.MainActivity
import com.lumenopen.lumenbox.app.ui.copyTextToClipboard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessageClipboardOnDeviceTest {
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
