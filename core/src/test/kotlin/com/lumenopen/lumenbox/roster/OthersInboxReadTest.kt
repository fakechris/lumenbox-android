package com.lumenopen.lumenbox.roster

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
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
}
