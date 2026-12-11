package com.lumenopen.lumenbox.app.words

import android.content.Context
import androidx.annotation.StringRes
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.ui.LocalFormats
import com.lumenopen.lumenbox.share.ShareLimits
import com.lumenopen.lumenbox.share.ShareRejection
import com.lumenopen.lumenbox.share.ShareRejectionProblem
import com.lumenopen.lumenbox.share.ShareSendProblem

/**
 * The words for a share (`INV-2276`): why something another app handed over was left out, and why
 * a share could not be sent. Core gives the kind, the resources give the sentence.
 */

/** The sentence for one thing that was left out of a share. */
fun ShareRejection.text(context: Context, limits: ShareLimits): String = when (problem) {
    ShareRejectionProblem.TOO_LARGE ->
        context.getString(R.string.share_problem_too_large, name, LocalFormats.byteSize(context, limits.maxFileBytes))
    ShareRejectionProblem.TOO_LARGE_IMAGE ->
        context.getString(R.string.share_problem_too_large, name, LocalFormats.byteSize(context, limits.maxImageBytes))
    ShareRejectionProblem.TOO_MUCH_ALTOGETHER ->
        context.getString(R.string.share_problem_too_much_altogether, name, LocalFormats.byteSize(context, limits.maxTotalBytes))
    ShareRejectionProblem.TOO_MANY -> context.getString(R.string.share_problem_too_many, limits.maxAttachments, name)
    else -> context.getString(problem.res(), name)
}

/** The sentence for why a share could not be sent. */
fun ShareSendProblem.text(context: Context): String = context.getString(res())

@StringRes
internal fun ShareRejectionProblem.res(): Int = when (this) {
    ShareRejectionProblem.FILE_ADDRESS -> R.string.share_problem_file_address
    ShareRejectionProblem.OWN_PROVIDER -> R.string.share_problem_own_provider
    ShareRejectionProblem.PRIVATE_FILE -> R.string.share_problem_private_file
    ShareRejectionProblem.UNSUPPORTED_ADDRESS -> R.string.share_problem_unsupported_address
    ShareRejectionProblem.UNREADABLE -> R.string.share_problem_unreadable
    ShareRejectionProblem.EMPTY_FILE -> R.string.share_problem_empty_file
    ShareRejectionProblem.TOO_LARGE -> R.string.share_problem_too_large
    ShareRejectionProblem.TOO_LARGE_IMAGE -> R.string.share_problem_too_large
    ShareRejectionProblem.TOO_MUCH_ALTOGETHER -> R.string.share_problem_too_much_altogether
    ShareRejectionProblem.TOO_MANY -> R.string.share_problem_too_many
}

@StringRes
internal fun ShareSendProblem.res(): Int = when (this) {
    ShareSendProblem.NOTHING_TO_SHARE -> R.string.share_send_problem_nothing_to_share
    ShareSendProblem.AGENT_REQUIRED -> R.string.share_send_problem_agent_required
    ShareSendProblem.CANNOT_START_CONVERSATION -> R.string.share_send_problem_cannot_start_conversation
    ShareSendProblem.REFUSED -> R.string.share_send_problem_refused
    ShareSendProblem.NOT_SAVED -> R.string.share_send_problem_not_saved
    ShareSendProblem.OTHERS_CAN_READ_NOW -> R.string.share_send_problem_others_can_read_now
    ShareSendProblem.TOO_LONG -> R.string.share_send_problem_too_long
    ShareSendProblem.CANNOT_WRITE_THERE -> R.string.share_send_problem_cannot_write_there
}
