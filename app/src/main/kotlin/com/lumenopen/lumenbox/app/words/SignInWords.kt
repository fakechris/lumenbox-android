package com.lumenopen.lumenbox.app.words

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OAuthProviderDescriptor
import com.lumenopen.lumenbox.auth.OAuthProviderKind
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.session.OrganisationPairingError

/**
 * The words for the sign-in problems core names (`INV-2764`): core hands over an [AuthProblem], this
 * file is the one place that turns it into a sentence from the resources, in the default language and
 * in Chinese. Both readers — the `@Composable` one and the plain one — go through the same [res]
 * mapping, so no reason can be translated two ways.
 */

/** The sentence for this sign-in problem, with the reason's own detail filled in where it belongs. */
@Composable
fun AuthProblem.text(argument: String? = null, httpStatus: Int? = null): String {
    val (id, args) = res(argument, httpStatus)
    return if (args.isEmpty()) stringResource(id) else stringResource(id, *args)
}

/** The sentence for this sign-in problem, outside composition (a banner, a notification, a test). */
fun AuthProblem.text(context: Context, argument: String? = null, httpStatus: Int? = null): String {
    val (id, args) = res(argument, httpStatus)
    return if (args.isEmpty()) context.getString(id) else context.getString(id, *args)
}

/**
 * Every sign-in reason's resource and the arguments its sentence leaves to be filled. Where the
 * sign-in screen already had the words for a reason's group, the mapping names that resource, so
 * what a person reads on those branches stays what it was.
 */
internal fun AuthProblem.res(argument: String?, httpStatus: Int?): Pair<Int, Array<Any>> = when (this) {
    AuthProblem.EMPTY_SERVER_ADDRESS -> R.string.sign_in_enter_server_address to emptyArray()
    AuthProblem.MALFORMED_SERVER_ADDRESS -> R.string.sign_in_server_address_invalid to arrayOf(argument.orEmpty())
    AuthProblem.SERVER_ADDRESS_MISSING_SCHEME -> R.string.sign_in_server_address_missing_scheme to emptyArray()
    AuthProblem.SERVER_ADDRESS_MISSING_HOST -> R.string.sign_in_server_address_missing_host to emptyArray()
    AuthProblem.SERVER_ADDRESS_WITH_CREDENTIALS -> R.string.sign_in_server_address_with_credentials to emptyArray()
    AuthProblem.HTTPS_REQUIRED -> R.string.sign_in_https_required to emptyArray()
    AuthProblem.NOT_ORGANISATION_SERVER -> R.string.sign_in_not_organisation_server to arrayOf(argument.orEmpty())
    AuthProblem.NO_OAUTH_PROVIDERS -> R.string.sign_in_no_sign_in_providers to emptyArray()
    AuthProblem.INVALID_AUTH_URL -> R.string.sign_in_authorization_url_invalid to emptyArray()
    AuthProblem.AUTH_URL_NOT_HTTPS -> R.string.sign_in_authorization_url_not_https to emptyArray()
    AuthProblem.OAUTH_REDIRECT_NOT_CONFIGURED -> R.string.sign_in_oauth_link_unconfigured to emptyArray()
    AuthProblem.INVALID_OAUTH_CALLBACK -> R.string.sign_in_oauth_callback_invalid to emptyArray()
    AuthProblem.UNEXPECTED_OAUTH_CALLBACK_PATH -> R.string.sign_in_oauth_callback_unexpected to emptyArray()
    AuthProblem.PKCE_EXPIRED -> R.string.organisation_sign_in_login_expired to emptyArray()
    AuthProblem.OAUTH_DENIED -> R.string.organisation_sign_in_authorization_denied to emptyArray()
    AuthProblem.OAUTH_STATE_MISMATCH -> R.string.organisation_sign_in_login_expired to emptyArray()
    AuthProblem.OAUTH_MISSING_CODE -> R.string.organisation_sign_in_invalid_response to emptyArray()
    AuthProblem.UNKNOWN_SIGN_IN_STATUS -> R.string.organisation_sign_in_invalid_response to emptyArray()
    AuthProblem.EXCHANGE_RESPONSE_MISSING_TOKENS -> R.string.organisation_sign_in_invalid_response to emptyArray()
    AuthProblem.REQUEST_FAILED_HTTP -> R.string.sign_in_request_failed_http to arrayOf(httpStatus ?: 0)
    AuthProblem.CONNECTION_MISSING -> R.string.sign_in_connection_missing to emptyArray()
    AuthProblem.MISSING_REFRESH_TOKEN -> R.string.sign_in_missing_refresh_token to emptyArray()
    AuthProblem.REFRESH_DENIED_HTTP -> R.string.sign_in_refresh_denied_http to arrayOf(httpStatus ?: 401)
    AuthProblem.REFRESH_FAILED_HTTP -> R.string.sign_in_refresh_failed_http to arrayOf(httpStatus ?: 0)
    AuthProblem.REFRESH_RESPONSE_MISSING_ACCESS_TOKEN -> R.string.sign_in_refresh_response_missing_access_token to emptyArray()
    AuthProblem.REFRESH_RESPONSE_MISSING_REFRESH_TOKEN -> R.string.sign_in_refresh_response_missing_refresh_token to emptyArray()
    AuthProblem.NO_PENDING_SIGN_IN -> R.string.organisation_sign_in_login_expired to emptyArray()
}

/** Why a scanned sign-in code did not sign this phone in, and what to do next. */
@Composable
fun OrganisationPairingError.text(): String = stringResource(res())

internal fun OrganisationPairingError.res(): Int = when (this) {
    OrganisationPairingError.CodeNotAccepted -> R.string.organisation_code_not_accepted
    OrganisationPairingError.AccessRemoved -> R.string.organisation_code_access_removed
    OrganisationPairingError.TooManyTries -> R.string.organisation_code_too_many_tries
    OrganisationPairingError.Server -> R.string.organisation_discovery_server
    OrganisationPairingError.Certificate -> R.string.organisation_discovery_certificate
    OrganisationPairingError.Network -> R.string.organisation_code_network
    OrganisationPairingError.Other -> R.string.organisation_code_other
}

/** The channel's name for a person: the server's word for it, or this app's word for the vendor. */
@Composable
fun OAuthProviderDescriptor.label(): String =
    displayName?.takeIf { it.isNotBlank() } ?: when (val kind = type) {
        is OpenEnum.Known -> kind.value.text()
        is OpenEnum.Other -> kind.rawValue
    }

/** The channel's name for a person, outside composition. */
fun OAuthProviderDescriptor.label(context: Context): String =
    displayName?.takeIf { it.isNotBlank() } ?: when (val kind = type) {
        is OpenEnum.Known -> kind.value.text(context)
        is OpenEnum.Other -> kind.rawValue
    }

/** The vendor's name as this app writes it. */
@Composable
fun OAuthProviderKind.text(): String = stringResource(
    when (this) {
        OAuthProviderKind.DINGTALK -> R.string.sign_in_provider_dingtalk
        OAuthProviderKind.FEISHU -> R.string.sign_in_provider_feishu
    },
)

/** The vendor's name as this app writes it, outside composition. */
fun OAuthProviderKind.text(context: Context): String = context.getString(
    when (this) {
        OAuthProviderKind.DINGTALK -> R.string.sign_in_provider_dingtalk
        OAuthProviderKind.FEISHU -> R.string.sign_in_provider_feishu
    },
)
