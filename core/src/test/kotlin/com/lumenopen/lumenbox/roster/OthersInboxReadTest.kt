package com.lumenopen.lumenbox.roster

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

/** What a failed read of another installation's inbox says about reaching it (INV-2760). */
class OthersInboxReadTest {
    @Test
    fun `an answer from the installation means it is reachable, even an error or an expired sign-in`() {
        assertFalse(OthersInboxRead.unreachableAfter(ApiEnvelopeException(403, ApiErrorEnvelope("access-removed", "gone"))))
        assertFalse(OthersInboxRead.unreachableAfter(ApiEnvelopeException(409, ApiErrorEnvelope("inbox-refused", "no"))))
        assertFalse(OthersInboxRead.unreachableAfter(OrganisationAuthException(AuthProblem.EMPTY_SERVER_ADDRESS)))
    }

    @Test
    fun `not getting through means unreachable`() {
        assertTrue(OthersInboxRead.unreachableAfter(IOException("timeout")))
        assertTrue(OthersInboxRead.unreachableAfter(IllegalStateException("Inbox operation failed with HTTP 503")))
    }

    @Test
    fun `a sign-in whose refresh got no readable answer never reached the installation`() {
        // The token ran out, and refreshing it got a 503 that is not the installation's envelope:
        // the inbox was never asked for.
        assertTrue(OthersInboxRead.unreachableAfter(OrganisationAuthException(AuthProblem.REFRESH_FAILED_HTTP, httpStatus = 503)))
    }

    @Test
    fun `a read is a value, except its own cancellation`() = runTest {
        assertTrue(OthersInboxRead.read {}.isSuccess)
        assertEquals(IOException("timeout").message, OthersInboxRead.read { throw IOException("timeout") }.exceptionOrNull()?.message)
        // Cancelling the coroutine that reads is not the installation failing: it is passed on,
        // and whoever waits on it does not publish a round that never finished.
        assertThrows(CancellationException::class.java) {
            runBlocking { OthersInboxRead.read { throw CancellationException("closed") } }
        }
    }

    @Test
    fun `a read that runs out of time did not get through, when whoever asked still waits`() = runTest {
        // What a timeout leaves, taken from a real one.
        val timedOut = runCatching { withTimeout(1) { delay(10_000) } }.exceptionOrNull() as TimeoutCancellationException

        val read = OthersInboxRead.read { throw timedOut }

        assertTrue(read.isFailure)
        assertTrue(OthersInboxRead.unreachableAfter(read.exceptionOrNull()!!))
        // The same exception in a coroutine that was cancelled: that is the cancellation, passed on.
        var passedOn = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().cancel()
            try {
                OthersInboxRead.read { throw timedOut }
            } catch (err: TimeoutCancellationException) {
                passedOn = true
            }
        }
        job.join()
        assertTrue(passedOn)
    }

    @Test
    fun `what a round publishes keeps what the active installation said meanwhile`() {
        val round = setOf("b", "c")
        // The round began with the active installation reached; its own read did not get through meanwhile.
        assertEquals(setOf("a", "b", "c"), OthersInboxRead.published(round, current = setOf("a"), activeId = "a"))
        // The round began with it not reached; its own read got through meanwhile.
        assertEquals(setOf("b", "c"), OthersInboxRead.published(round, current = emptySet(), activeId = "a"))
        // The round says nothing of the active installation, whatever it read: what is current stands.
        assertEquals(setOf("a", "b"), OthersInboxRead.published(setOf("a", "b"), current = setOf("a"), activeId = "a"))
        assertEquals(setOf("b"), OthersInboxRead.published(setOf("a", "b"), current = emptySet(), activeId = "a"))
        // With no active installation, the round's answer is the whole of it.
        assertEquals(setOf("a", "b"), OthersInboxRead.published(setOf("a", "b"), current = setOf("a"), activeId = null))
    }
}
