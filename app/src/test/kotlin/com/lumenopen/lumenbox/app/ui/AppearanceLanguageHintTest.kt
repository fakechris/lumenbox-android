package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.app.R
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The sentence under the language row says what the row really opens on the system in hand (`INV-2764`).
 */
class AppearanceLanguageHintTest {
    @Test
    fun `Android 13 and later speak of this app's own setting`() {
        assertEquals(R.string.appearance_language_hint, appearanceLanguageHintRes(sdkInt = 33))
        assertEquals(R.string.appearance_language_hint, appearanceLanguageHintRes(sdkInt = 35))
    }

    @Test
    fun `before that the sentence says the whole phone moves`() {
        // The row opens the phone's language list there, so a sentence about "this app" would be untrue.
        assertEquals(R.string.appearance_language_hint_system, appearanceLanguageHintRes(sdkInt = 32))
        assertEquals(R.string.appearance_language_hint_system, appearanceLanguageHintRes(sdkInt = 28))
    }
}
