package com.lumenopen.lumenbox.app.words

import android.content.Context
import com.lumenopen.lumenbox.auth.OrganisationAuthException

/**
 * What a failure that reaches a screen says there (`INV-2764`). A sign-in failure says its
 * problem's own words, with the details it carries: the exception's `message` is a short English
 * line for logs, and a screen that shows it shows a code. Anything else says what it always said.
 */
fun Throwable.failureText(context: Context): String? = when (this) {
    is OrganisationAuthException -> problem.text(context, argument, httpStatus)
    else -> message
}
