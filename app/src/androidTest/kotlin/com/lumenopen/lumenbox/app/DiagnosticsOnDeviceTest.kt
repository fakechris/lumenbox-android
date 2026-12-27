package com.lumenopen.lumenbox.app

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.lumenopen.lumenbox.app.health.HealthApplication
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DiagnosticsOnDeviceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun diagnosticsBeforePairingClearOnlyLocalReportsAndForgetSharing() {
        val app = ui.activity.application as HealthApplication
        val reports = app.getSharedPreferences("release_health", Context.MODE_PRIVATE)
        val choices = app.getSharedPreferences("health_choices", Context.MODE_PRIVATE)
        fun node(label: Int) = ui.onNodeWithText(app.getString(label))
        node(R.string.health_title).performScrollTo().performClick()
        node(R.string.health_device_only).assertIsDisplayed()
        node(R.string.health_detail).performScrollTo().assertIsDisplayed()
        node(R.string.health_clear).performScrollTo().assertIsDisplayed()
        try {
            node(R.string.health_trace_off).performScrollTo().assertIsDisplayed()
            node(R.string.health_trace).performScrollTo().assertIsOff().performClick()
            node(R.string.health_trace_on).performScrollTo().assertIsDisplayed()
            node(R.string.health_trace).assertIsOn()
            assertTrue(choices.contains("traceConsent"))
            reports.edit().putString("journeys", "{}").putString("queue", "[]").commit()
            choices.edit().putString("share", "https://example.org").commit()
            node(R.string.health_local).performScrollTo().assertIsOn().performClick()
            node(R.string.health_off).assertIsDisplayed()
            node(R.string.health_scope_off).assertIsDisplayed()
            assertTrue(reports.all.isEmpty())
            assertFalse(choices.contains("traceConsent"))
            assertFalse(choices.contains("share"))
            assertFalse(choices.getBoolean("enabled", true))
            ui.activityRule.scenario.recreate()
            node(R.string.health_local).assertIsOff().performClick()
            node(R.string.health_device_only).assertIsDisplayed()
            assertTrue(choices.getBoolean("enabled", false))
            assertFalse(choices.contains("share"))
            node(R.string.health_trace_off).performScrollTo().assertIsDisplayed()
            node(R.string.health_back).performClick()
            node(R.string.pairing_scan).assertIsDisplayed()
        } finally {
            ui.runOnIdle { app.health.refresh(enabled = true, tracing = false) }
        }
    }
}
