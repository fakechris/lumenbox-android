package com.lumenopen.lumenbox.app.compat

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.MainActivity
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.ui.OnboardingHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnboardingHeaderOnDeviceTest {
    @Test
    fun theSystemsBackIsTheHeadersWhileItIsOffered() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var backs = 0
            scenario.onActivity { activity ->
                activity.setContent { OnboardingHeader("Mac", onBack = { backs++ }, backEnabled = true) }
            }
            // The header answers Back once it is composed, which waiting for an idle main thread does not promise.
            val deadline = SystemClock.uptimeMillis() + 5_000
            var answers = false
            while (!answers && SystemClock.uptimeMillis() < deadline) {
                scenario.onActivity { answers = it.onBackPressedDispatcher.hasEnabledCallbacks() }
                if (!answers) SystemClock.sleep(50)
            }
            assertTrue("The header must answer the system's Back", answers)
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            assertEquals(1, backs)
        }
    }

    @Test
    fun longTitleDoesNotCompressBackAt320DpScreenWidth() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val label = instrumentation.targetContext.getString(R.string.pairing_back)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                        Column(Modifier.width(288.dp)) {
                            OnboardingHeader(
                                "Connect a personal Mac",
                                onBack = {},
                                backEnabled = true,
                            )
                            OnboardingHeader("Mac", onBack = {}, backEnabled = true)
                        }
                    }
                }
            }
            val automation = instrumentation.uiAutomation
            val deadline = SystemClock.uptimeMillis() + 5_000
            var buttons = emptyList<AccessibilityNodeInfo>()
            while (buttons.size != 2 && SystemClock.uptimeMillis() < deadline) {
                buttons = automation.rootInActiveWindow?.nodesWithText(label).orEmpty()
                if (buttons.size != 2) SystemClock.sleep(50)
            }
            assertEquals("Both Back labels must be visible", 2, buttons.size)
            val (longTitleButton, shortTitleButton) = buttons.sortedBy { it.bounds().top }
            assertEquals(shortTitleButton.bounds().width(), longTitleButton.bounds().width())
            assertEquals(shortTitleButton.bounds().height(), longTitleButton.bounds().height())
            assertTrue(longTitleButton.bounds().width() > 0)
        }
    }

    private fun AccessibilityNodeInfo.bounds() = Rect().also { getBoundsInScreen(it) }

    private fun AccessibilityNodeInfo.nodesWithText(label: String): List<AccessibilityNodeInfo> = buildList {
        if (text?.toString() == label) add(this@nodesWithText)
        for (index in 0 until childCount) getChild(index)?.let { addAll(it.nodesWithText(label)) }
    }
}
