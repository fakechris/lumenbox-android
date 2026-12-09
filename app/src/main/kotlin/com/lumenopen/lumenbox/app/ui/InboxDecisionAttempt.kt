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
 */
internal suspend fun runInboxDecision(
    readCached: () -> List<InboxDecisionItem>,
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
 * The sentence of a failure that is to outlive the dock (`INV-2584`). The dock leaves with its
 * card and would take the sentence with it — and a card that left after "save" looks saved.
 * Nothing when the card is still in the cache: the dock is there to say it itself. Nothing when
 * nothing failed.
 */
internal fun sentenceForAGoneCard(itemId: String, cached: List<InboxDecisionItem>, failure: String?): String? =
    failure?.takeIf { cached.none { it.id == itemId } }
