package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.contract.InboxDecisionItem
import kotlin.coroutines.cancellation.CancellationException

/**
 * One attempt to answer something that waits in the inbox, as every screen that answers runs it
 * (`INV-2584`). Once the attempt is over — made or failed — the screen takes what the cache holds:
 * the attempt itself takes out of the cache a card the server no longer has, and that card must
 * not stay on the screen as something that can be answered again. How it went still comes back to
 * the caller, to be worded. A cache that cannot be read says nothing about what to show, and the
 * screen is left as it is. The coroutine's own cancellation is passed on.
 *
 * [readCached] answers null when the cache will not open. That is not an empty inbox: the screen
 * is left as it is, and no card is taken off it because the store did not answer.
 */
internal suspend fun runInboxDecision(
    readCached: () -> List<InboxDecisionItem>?,
    onSettled: (List<InboxDecisionItem>) -> Unit,
    attempt: suspend () -> Unit,
) {
    try {
        attempt()
    } finally {
        val cached = try {
            readCached()
        } catch (err: CancellationException) {
            throw err
        } catch (_: Exception) {
            null
        }
        cached?.let(onSettled)
    }
}

/**
 * Whether a secret is still asked for on a screen: only while its card is in the screen's list.
 * The server may have stopped asking for it while it was being answered, and the attempt found out.
 */
internal fun stillAsked(promptId: String, items: List<InboxDecisionItem>): Boolean = items.any { it.id == promptId }

/**
 * The prompt a screen keeps open once an attempt is over: the one it had, if its card is still in
 * the list. The list may now hold another card of the same conversation for the dock to show —
 * the prompt of the card that left closes with it, and cannot be submitted again.
 */
internal fun promptStillAsked(
    prompt: InboxDecisionItem.SecretPrompt?,
    items: List<InboxDecisionItem>,
): InboxDecisionItem.SecretPrompt? = prompt?.takeIf { stillAsked(it.id, items) }

/**
 * The sentence of a failure that is to outlive the dock (`INV-2584`). The dock leaves with its
 * card and would take the sentence with it — and a card that left after "save" looks saved.
 * Nothing when the card is still in the cache: the dock is there to say it itself. Nothing when
 * the cache could not be read: whether the card left is not known. Nothing when nothing failed.
 */
internal fun sentenceForAGoneCard(itemId: String, cached: List<InboxDecisionItem>?, failure: String?): String? =
    failure?.takeIf { cached != null && cached.none { it.id == itemId } }

/**
 * The sentence the conversation page shows as its error line. What the page was told about a card
 * that left comes first: it is the latest thing that happened, and the dock that would have said
 * it is gone — hidden behind an older error it would read as "saved". Without one, the page's
 * order is what it was: the page's own feedback, then the composer's, then the preview's.
 */
internal fun conversationPageError(goneCard: String?, feedback: String?, picker: String?, preview: String?): String? =
    goneCard ?: feedback ?: picker ?: preview
