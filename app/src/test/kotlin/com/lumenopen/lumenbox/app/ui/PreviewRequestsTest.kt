package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import kotlin.coroutines.Continuation
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PreviewRequestsTest {
    @Test
    fun lateSuccessAndFailureCannotReplaceNewPreviewOrReopenDismissedDialog() = runBlocking {
        val requests = PreviewRequests(this)
        for (replace in listOf(true, false)) {
            for (late in listOf(Result.success("old"), Result.failure(IllegalStateException()))) {
                lateinit var first: Continuation<String>
                val results = mutableListOf<Result<String>>()
                requests.open({ suspendCoroutine<String> { first = it } }) { results.add(it) }
                yield()
                if (replace) requests.open({ "new" }) { results.add(it) } else requests.cancel()
                yield()
                first.resumeWith(late)
                yield()
                assertEquals(if (replace) listOf(Result.success("new")) else emptyList(), results)
            }
        }
    }

    @Test
    fun currentFailureReachesCaller() = runBlocking {
        val error = OrganisationAuthException(AuthProblem.MISSING_REFRESH_TOKEN)
        var received: Throwable? = null
        PreviewRequests(this).open<String>({ throw error }) { received = it.exceptionOrNull() }
        yield()
        assertSame(error, received)
    }

    @Test
    fun onlyRecoverableAuthenticationFailuresPromptSignIn() {
        assertTrue(OrganisationAuthException(AuthProblem.MISSING_REFRESH_TOKEN).previewNeedsSignIn())
        assertTrue(OrganisationAuthException(AuthProblem.REFRESH_DENIED_HTTP).previewNeedsSignIn())
        assertFalse(OrganisationAuthException(AuthProblem.REFRESH_FAILED_HTTP).previewNeedsSignIn())
        assertTrue(ApiEnvelopeException(401, ApiErrorEnvelope("unauthorized", "")).previewNeedsSignIn())
        assertFalse(ApiEnvelopeException(401, ApiErrorEnvelope("access-removed", "")).previewNeedsSignIn())
        assertFalse(ApiEnvelopeException(403, ApiErrorEnvelope("forbidden", "")).previewNeedsSignIn())
    }
}
