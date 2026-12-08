package com.lumenopen.lumenbox.roster

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import org.junit.jupiter.api.Assertions.assertFalse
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
}
