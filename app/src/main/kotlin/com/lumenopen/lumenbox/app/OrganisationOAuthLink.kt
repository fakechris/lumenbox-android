package com.lumenopen.lumenbox.app

import android.content.Context
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.net.Uri
import android.os.Build

internal fun organisationOAuthLinkIsVerified(context: Context): Boolean {
    val redirect = Uri.parse(BuildConfig.ORGANISATION_OAUTH_REDIRECT)
    // Android 11 and earlier route autoVerify links themselves but do not expose verification state.
    if (redirect.scheme != "https" || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
    val manager = context.getSystemService(DomainVerificationManager::class.java) ?: return false
    val state = runCatching { manager.getDomainVerificationUserState(context.packageName) }.getOrNull() ?: return false
    return state.isLinkHandlingAllowed &&
        state.hostToStateMap[redirect.host] == DomainVerificationUserState.DOMAIN_STATE_VERIFIED
}
