package com.lumenopen.lumenbox.app.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** When a word a keyboard is still composing may be sent as it reads. */
class KeyboardLanguageTest {
    @Test
    fun `a keyboard that writes what it shows does not hold Send back`() {
        for (tag in listOf("en-US", "en_GB", "fr", "ko-KR", "de-CH")) assertTrue(composedTextIsAsMeant(primaryLanguage(tag)), tag)
    }

    @Test
    fun `pinyin and kana are held until they are chosen`() {
        for (tag in listOf("zh-CN", "zh_TW", "zh-Hans-CN", "yue-HK", "ja-JP")) assertFalse(composedTextIsAsMeant(primaryLanguage(tag)), tag)
    }

    @Test
    fun `a keyboard that may turn Latin letters into another script is held until it has`() {
        for (tag in listOf("hi", "hi-Latn", "bn_IN", "ta-IN", "ur")) assertFalse(composedTextIsAsMeant(primaryLanguage(tag)), tag)
    }

    @Test
    fun `a keyboard that does not say its language is held too`() {
        for (tag in listOf(null, "", "und", "zz")) assertFalse(composedTextIsAsMeant(primaryLanguage(tag)), tag.toString())
        assertEquals("zh", primaryLanguage("zh_CN_#Hans"))
    }
}
