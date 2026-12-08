package com.lumenopen.lumenbox.roster

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import kotlin.coroutines.cancellation.CancellationException

/**
 * What a read of another installation's inbox says about that installation (`INV-2760`). The box
 * over every installation counts each installation's inbox from its own read; when a read fails,
 * whether the installation can be reached at all right now is the one thing worth keeping.
 */
object OthersInboxRead {
    /**
     * Whether an installation whose inbox read ended in [error] counts as unreachable now. An
     * error envelope is the installation's own answer — access removed, a refusal — so it is
     * reachable, only not usable, and its cached count stands. A sign-in that ran out is the same
     * answer, unless the sign-in was never refreshed because its refresh got no answer it could
     * read (`REFRESH_FAILED_HTTP`): then nothing reached the installation. Anything else (a
     * timeout, a connection that did not open) is this phone not getting through: what is cached
     * may be long old, so it is not counted, and the box names the installation instead.
     */
    fun unreachableAfter(error: Throwable): Boolean = when {
        error is ApiEnvelopeException -> false
        error is OrganisationAuthException && error.problem != AuthProblem.REFRESH_FAILED_HTTP -> false
        else -> true
    }

    /**
     * Runs a read of an inbox so that its failure is a value the caller looks at, not something a
     * loop stops for. The coroutine's own cancellation is not a failure of the installation and
     * is passed on: a round that was cancelled says nothing about reachability.
     */
    suspend fun <T> read(read: suspend () -> T): Result<T> = try {
        Result.success(read())
    } catch (err: CancellationException) {
        throw err
    } catch (err: Exception) {
        Result.failure(err)
    }
}
