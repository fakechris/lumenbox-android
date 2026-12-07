package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.inbox.InboxRefusedException
import com.lumenopen.lumenbox.security.StepUpAuthenticationException

/**
 * What a failure is logged as (`INV-2764`): its kind and the codes it carries — never its message,
 * and never the throwable itself with its causes. A message can quote a response body, and a body
 * can carry a token.
 */
internal fun failureName(error: Throwable): String {
    val codes = when (error) {
        is ApiEnvelopeException -> "HTTP ${error.statusCode} ${error.envelope.code}"
        is OrganisationAuthException -> error.problem.name + (error.httpStatus?.let { " HTTP $it" } ?: "")
        is InboxRefusedException -> error.reason.name
        is StepUpAuthenticationException -> error.problem.name
        else -> null
    }
    return if (codes == null) {
        error::class.java.simpleName
    } else {
        "${error::class.java.simpleName} ($codes)"
    }
}
