package com.lumenopen.lumenbox.app.ui

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Languages whose keyboards compose one thing (pinyin, kana) and put another in its place. Those of
 * South Asia are often typed in Latin letters under the same tag as the script those letters become.
 */
private val CONVERTED_LANGUAGES = setOf(
    "zh", "yue", "cmn", "wuu", "nan", "hak", "ja",
    "hi", "bn", "mr", "gu", "pa", "ta", "te", "kn", "ml", "or", "as", "ne", "si", "sa", "ur", "sd", "ks", "kok", "mai", "doi", "brx", "mni", "sat",
)

/** A keyboard's way of naming no language: undetermined, no linguistic content, "alphabet". */
private val NO_LANGUAGE = setOf("und", "zxx", "zz")

/**
 * Whether text a keyboard is still composing already reads as the person means it. A keyboard that
 * does not say its language is treated as one that converts: holding Send back costs a tap, sending
 * half-typed pinyin cannot be taken back.
 */
internal fun composedTextIsAsMeant(language: String?): Boolean =
    !language.isNullOrBlank() && language !in CONVERTED_LANGUAGES && language !in NO_LANGUAGE

/** The primary language of a keyboard's tag: `zh` of `zh-CN`, `en` of `en_US`, or none. */
internal fun primaryLanguage(tag: String?): String? =
    tag?.substringBefore('-')?.substringBefore('_')?.lowercase()?.takeIf { it.isNotBlank() }

/** The language of the keyboard in use, as the keyboard itself declares it. */
internal fun currentKeyboardLanguage(context: Context): String? {
    val subtype = context.getSystemService(InputMethodManager::class.java)?.currentInputMethodSubtype ?: return null
    @Suppress("DEPRECATION")
    return primaryLanguage(subtype.languageTag.ifBlank { subtype.locale })
}

/** How the composer learns the keyboard's language; a device test names one of its own. */
internal val LocalKeyboardLanguage = staticCompositionLocalOf<(Context) -> String?> { ::currentKeyboardLanguage }
