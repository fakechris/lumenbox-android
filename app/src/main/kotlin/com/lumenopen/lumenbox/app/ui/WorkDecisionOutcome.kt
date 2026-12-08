package com.lumenopen.lumenbox.app.ui

import kotlin.coroutines.cancellation.CancellationException
import com.lumenopen.lumenbox.inbox.WorkDecisionRefusedException

/**
 * How a decision made in a task's detail ended (`INV-2762`): sent, waiting for the network in the
 * offline queue, refused by the server in its own words, or failed for a reason this phone cannot
 * name better than "it failed".
 */
internal sealed interface DecisionResult {
    data object Sent : DecisionResult
    data object Queued : DecisionResult
    data class Refused(val reason: String) : DecisionResult
    data class Failed(val cause: Throwable) : DecisionResult
}

/**
 * Makes one decision and says how it ended. A refusal keeps the server's sentence word for word,
 * for the detail to show as it came; anything else that goes wrong is one failure. The coroutine's
 * own cancellation is not a failure and is passed on.
 */
internal suspend fun runWorkDecision(send: suspend () -> Boolean): DecisionResult = try {
    if (send()) DecisionResult.Sent else DecisionResult.Queued
} catch (err: CancellationException) {
    throw err
} catch (err: WorkDecisionRefusedException) {
    DecisionResult.Refused(err.reason)
} catch (err: Exception) {
    DecisionResult.Failed(err)
}

/**
 * Reads again what the decision changed, unless the decision did not go. A read that fails after a
 * decision that went — or that waits in the queue — says nothing about the decision: offline the
 * phone cannot read, and the decision is still where it was put. So that failure is not passed on
 * and nothing is shown for it; the next read, when the phone is back online, shows what changed.
 */
/**
 * One part of a read, kept apart from the others: its failure is that part's own to show, and is
 * passed on as a value instead of ending everything that was to be read after it. The coroutine's
 * own cancellation is not a failure and is passed on.
 */
internal suspend fun <T> readPart(read: suspend () -> T): Result<T> = try {
    Result.success(read())
} catch (err: CancellationException) {
    throw err
} catch (err: Exception) {
    Result.failure(err)
}

internal suspend fun afterWorkDecision(result: DecisionResult, reread: suspend () -> Unit) {
    if (result is DecisionResult.Failed) return
    try {
        reread()
    } catch (err: CancellationException) {
        throw err
    } catch (_: Exception) {
        // Nothing to show: the decision itself is not in question (see above).
    }
}
