package com.lumenopen.lumenbox.app

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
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
 *
 * The language expected is the one the person chose for this app in the system's settings, from
 * Android 13 (README, *Strings and languages*); else the first of the device's preferences that
 * the app carries — a device preferring French and then Chinese has the app in Chinese — else
 * the app's default, English. Which that is for a list of preferences is said by
 * [languageExpectedOf], and read on the device with lists of its own.
 */
@RunWith(AndroidJUnit4::class)
class LanguageOnDeviceTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun theAppSpeaksTheDevicesLanguage() {
        val chosen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.getSystemService(LocaleManager::class.java)?.applicationLocales
        } else {
            null
        }
        assertEquals(languageExpectedOf(Resources.getSystem().configuration.locales, chosen), languageShown())
    }

    @Test
    fun theLanguageExpectedIsTheOneChosenForTheAppElseTheFirstOneTheAppCarries() {
        fun device(vararg tags: String): LocaleList = LocaleList.forLanguageTags(tags.toList().joinToString(","))
        // The device's preferences in their order: the first the app carries, and English where it carries none.
        assertEquals("zh", languageExpectedOf(device("fr-FR", "zh-CN"), null))
        assertEquals("zh", languageExpectedOf(device("zh-CN", "en-US"), null))
        assertEquals("en", languageExpectedOf(device("en-US", "zh-CN"), null))
        assertEquals(ENGLISH, languageExpectedOf(device("fr-FR", "de-DE"), null))
        assertEquals(ENGLISH, languageExpectedOf(LocaleList.getEmptyLocaleList(), null))
        // A language chosen for this app stands first, whatever the device prefers; none chosen, and
        // the device's preferences are read as before.
        assertEquals("zh", languageExpectedOf(device("en-US"), device("zh-CN")))
        assertEquals("zh", languageExpectedOf(device("fr-FR", "ja-JP"), device("zh-CN")))
        assertEquals("en", languageExpectedOf(device("zh-CN"), device("en-US")))
        assertEquals("zh", languageExpectedOf(device("fr-FR", "zh-CN"), LocaleList.getEmptyLocaleList()))
        assertEquals(ENGLISH, languageExpectedOf(device("fr-FR", "de-DE"), LocaleList.getEmptyLocaleList()))
    }

    @Test
    fun theAppSpeaksTheLanguageTheRunAskedFor() {
        val asked = InstrumentationRegistry.getArguments().getString("expectedLanguage")
        assumeTrue("the run did not say which language it asked for", asked != null)
        assertEquals(asked, languageShown())
    }

    /**
     * The language the app is to show: [chosen] for it from Android 13, where one was; else the
     * first of the [device]'s preferences the app carries; else its default, English.
     */
    private fun languageExpectedOf(device: LocaleList, chosen: LocaleList?): String =
        chosen?.takeIf { !it.isEmpty }?.get(0)?.language
            ?: (0 until device.size()).mapNotNull { device[it]?.language }.firstOrNull { it in LANGUAGES }
            ?: ENGLISH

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
