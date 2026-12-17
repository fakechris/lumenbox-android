package com.lumenopen.lumenbox.app.words

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.inbox.InboxRefusal
import com.lumenopen.lumenbox.relay.NoiseRelayException
import com.lumenopen.lumenbox.security.StepUpProblem
import java.io.IOException

/**
 * The words for the inbox's and step-up's typed reasons (`INV-2764`): core gives the kind, the
 * resources give the sentence. Both readers go through the same [res] mapping, so no reason can be
 * translated two ways.
 */

/** The sentence for why an inbox item is not answered here, as the Compose UI reads it. */
@Composable
fun InboxRefusal.text(): String = stringResource(res())

/** The sentence for why an inbox item is not answered here, outside Compose. */
fun InboxRefusal.text(context: Context): String = context.getString(res())

@StringRes
internal fun InboxRefusal.res(): Int = when (this) {
    InboxRefusal.ALLOW_NOT_OFFERED -> R.string.inbox_problem_allow_not_offered
    InboxRefusal.DENY_NOT_OFFERED -> R.string.inbox_problem_deny_not_offered
    InboxRefusal.ONLY_ONCE -> R.string.inbox_problem_only_once
    InboxRefusal.ANSWER_NOT_OFFERED -> R.string.inbox_problem_answer_not_offered
    InboxRefusal.APPROVE_NOT_OFFERED -> R.string.inbox_problem_approve_not_offered
    InboxRefusal.REJECT_NOT_OFFERED -> R.string.inbox_problem_reject_not_offered
    InboxRefusal.REJECTION_REASON_REQUIRED -> R.string.inbox_problem_rejection_reason_required
    InboxRefusal.REJECTION_REASON_TOO_LONG -> R.string.inbox_problem_rejection_reason_too_long
    InboxRefusal.EDIT_NOT_OFFERED -> R.string.inbox_problem_edit_not_offered
    InboxRefusal.DISMISS_NOT_OFFERED -> R.string.inbox_problem_dismiss_not_offered
    // Same sentence as the screen's own line for admin-only secrets.
    InboxRefusal.SECRET_NOT_OFFERED_HERE -> R.string.inbox_handle_on_page_admin
    InboxRefusal.SECRET_EMPTY -> R.string.inbox_problem_secret_empty
    InboxRefusal.SECRET_OFFLINE -> R.string.inbox_problem_secret_offline
}

@StringRes
internal fun stepUpEnvelopeFailureResOrNull(failure: ApiEnvelopeException): Int? = when (failure.envelope.code) {
    "step-up-invalid", "step-up-required" -> R.string.inbox_draft_device_verification_failed
    else -> null
}

@StringRes
internal fun draftDecisionFailureRes(failure: Throwable): Int = when (failure) {
    is ApiEnvelopeException -> stepUpEnvelopeFailureResOrNull(failure) ?: when (failure.envelope.code) {
        "api-not-found" -> if (failure.statusCode == 404) R.string.inbox_draft_already_handled else R.string.inbox_draft_decision_failed
        "inbox-answer-invalid", "api-param-invalid" -> R.string.inbox_draft_decision_invalid
        else -> R.string.inbox_draft_decision_failed
    }
    is IOException, is NoiseRelayException -> R.string.inbox_draft_connection_failed
    else -> R.string.inbox_draft_decision_failed
}

/** The sentence for why a high-risk answer could not be confirmed, as the Compose UI reads it. */
@Composable
fun StepUpProblem.text(): String = stringResource(res())

/** The sentence for why a high-risk answer could not be confirmed, outside Compose. */
fun StepUpProblem.text(context: Context): String = context.getString(res())

@StringRes
internal fun StepUpProblem.res(): Int = when (this) {
    StepUpProblem.SCREEN_LOCK_REQUIRED -> R.string.inbox_problem_step_up_screen_lock_required
    StepUpProblem.EXPLICIT_CODE_MISMATCH -> R.string.inbox_problem_step_up_code_mismatch
    StepUpProblem.AUTHENTICATOR_UNAVAILABLE -> R.string.inbox_problem_step_up_authenticator_unavailable
    StepUpProblem.DEVICE_CREDENTIAL_ID_MISSING -> R.string.inbox_problem_step_up_device_id_missing
    StepUpProblem.EMPTY_PROOF -> R.string.inbox_problem_step_up_empty_proof
    StepUpProblem.KEY_ENTRY_MISSING -> R.string.inbox_problem_step_up_key_missing
    StepUpProblem.AUTHENTICATION_FAILED -> R.string.inbox_problem_step_up_auth_failed
}
