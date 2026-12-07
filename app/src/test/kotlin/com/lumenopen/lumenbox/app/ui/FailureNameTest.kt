package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.inbox.InboxRefusal
import com.lumenopen.lumenbox.inbox.InboxRefusedException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * What a failure is logged as (`INV-2764`): its kind and its codes. A message that quotes a
 * response body — and so a token — never reaches the log.
 */
class FailureNameTest {
    private val canary = "CANARY-TOKEN-9f3c1a"

    @Test
    fun `a failure is named by its kind and its codes, whatever its message says`() {
        val failure = IOException("Unexpected JSON at offset 12: {\"accessToken\":\"$canary\"}", IllegalStateException("caused by $canary"))

        val name = failureName(failure)

        assertEquals("IOException", name)
        assertFalse(name.contains(canary), "the message is not logged")
    }

    @Test
    fun `an API failure carries its status and code, and nothing of its error text`() {
        val failure = ApiEnvelopeException(409, ApiErrorEnvelope(code = "decision-refused", error = "refused because $canary"))

        assertEquals("ApiEnvelopeException (HTTP 409 decision-refused)", failureName(failure))
    }

    @Test
    fun `a sign-in failure carries its problem and status`() {
        assertEquals(
            "OrganisationAuthException (REFRESH_FAILED_HTTP HTTP 503)",
            failureName(OrganisationAuthException(AuthProblem.REFRESH_FAILED_HTTP, httpStatus = 503, message = "auth: REFRESH_FAILED_HTTP $canary")),
        )
        assertEquals(
            "OrganisationAuthException (MISSING_REFRESH_TOKEN)",
            failureName(OrganisationAuthException(AuthProblem.MISSING_REFRESH_TOKEN)),
        )
    }

    @Test
    fun `a refusal or an identity problem is named by its reason`() {
        assertEquals("InboxRefusedException (ANSWER_NOT_OFFERED)", failureName(InboxRefusedException(InboxRefusal.ANSWER_NOT_OFFERED)))
    }
}
