package com.lumenopen.lumenbox.app

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The app speaks the language the device does, and the language the run asked for (`INV-2764`).
 * CI runs the device tests in English and in Chinese, after setting the emulator's language; this
 * is what says the app really was in that language — in another language every other test would
 * pass the same. The run asks with
 * `-Pandroid.testInstrumentationRunnerArguments.expectedLanguage=zh`.
 */
@RunWith(AndroidJUnit4::class)
class LanguageOnDeviceTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun theAppSpeaksTheDevicesLanguage() {
        val device = Resources.getSystem().configuration.locales[0]?.language
        // A language the app does not carry reads as its default, English.
        val expected = if (device in LANGUAGES) device!! else ENGLISH
        assertEquals(expected, languageShown())
    }

    @Test
    fun theAppSpeaksTheLanguageTheRunAskedFor() {
        val asked = InstrumentationRegistry.getArguments().getString("expectedLanguage")
        assumeTrue("the run did not say which language it asked for", asked != null)
        assertEquals(asked, languageShown())
    }

    /** In which of its languages the app says its probe string, by what the string says in each. */
    private fun languageShown(): String? {
        val shown = app.getString(R.string.conversation_back_to_list)
        return LANGUAGES.firstOrNull { shown == probeIn(it) }
    }

    private fun probeIn(language: String): String =
        app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocales(LocaleList.forLanguageTags(language)) })
            .getString(R.string.conversation_back_to_list)

    private companion object {
        const val ENGLISH = "en"
        val LANGUAGES = listOf(ENGLISH, "zh")
    }
}
