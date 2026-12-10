package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.app.i18n.RepoRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.io.path.readLines

/**
 * How the screens settle after an attempt to answer (`INV-2584`), read off the source. The logic
 * is in `InboxDecisionAttempt.kt` and is tested there; this is whether each screen calls it the
 * way the person needs, since no screen can be shown in a unit test.
 */
class InboxDecisionWiringTest {
    private fun lines(file: String): List<String> =
        RepoRoot.path.resolve("app/src/main/kotlin/com/lumenopen/lumenbox/app/ui/$file").readLines()

    @Test
    fun `a screen settles on a cache that says when it could not be read`() {
        val strict = "readCached = { coordinator.readCachedItemsOrNull() }"
        assertEquals(1, lines("NeedDockView.kt").count { it.contains(strict) }, "the dock")
        assertEquals(1, lines("NeedsYouInboxSection.kt").count { it.contains(strict) }, "the list")
    }

    @Test
    fun `a prompt closes with its card, in the dock too`() {
        val resets = "activeSecretPrompt = promptStillAsked(activeSecretPrompt, cached)"
        assertTrue(lines("NeedDockView.kt").any { it.contains(resets) }, "the dock forgets a prompt whose card left, a failed attempt included")
        assertTrue(lines("NeedsYouInboxSection.kt").any { it.contains(resets) }, "the list forgets it too: a later sync that lists the card again must not reopen the sheet by itself")
        assertTrue(lines("NeedsYouInboxSection.kt").any { it.contains("promptStillAsked(activeSecretPrompt, items)") })
    }

    @Test
    fun `the sentence of a gone card is what the conversation page shows first`() {
        val page = lines("ConversationAndBoardSection.kt")
        assertTrue(page.any { it.contains("onCardGoneFeedback = { goneCardFeedback = it }") })
        assertTrue(page.any { it.contains("conversationPageError(goneCardFeedback, feedback, localPickerError, previewError)") })
    }
}
