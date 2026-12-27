package com.lumenopen.lumenbox.app

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.ui.MeAppearanceState
import com.lumenopen.lumenbox.me.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PageBackgroundOnDeviceTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun welcomeAndDiagnosticsFollowTheSelectedTheme() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val appearance = MeAppearanceState(context)
        val original = appearance.themeMode
        try {
            for ((mode, expected) in listOf(ThemeMode.LIGHT to Color.White, ThemeMode.DARK to darkColorScheme().surface)) {
                appearance.chooseTheme(mode)
                ActivityScenario.launch(MainActivity::class.java).use {
                    assertPageColor(expected)
                    compose.onNodeWithText(context.getString(R.string.health_title)).performScrollTo().performClick()
                    compose.onNodeWithText(context.getString(R.string.health_back)).assertExists()
                    assertPageColor(expected)
                }
            }
        } finally {
            appearance.chooseTheme(original)
        }
    }

    private fun assertPageColor(expected: Color) {
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        // Both pages inset their content; sample the exposed margin, not a control.
        assertEquals(expected.toArgb(), pixels[4, pixels.height / 2].toArgb())
    }
}
