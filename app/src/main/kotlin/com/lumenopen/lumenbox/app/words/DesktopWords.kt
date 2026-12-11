package com.lumenopen.lumenbox.app.words

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.desktop.DesktopWatchProblem
import com.lumenopen.lumenbox.session.MacSessionProblem

/**
 * The words for the desktop watch's and the personal Mac's typed reasons (`INV-2764`): core gives
 * the kind, the resources give the sentence. Both readers go through the same [res] mappings, so
 * no reason can be translated two ways.
 */

/** The sentence for how watching a desktop ended, as the Compose UI reads it. */
@Composable
fun DesktopWatchProblem.text(): String = stringResource(res())

/** The sentence for how watching a desktop ended, outside Compose. */
fun DesktopWatchProblem.text(context: Context): String = context.getString(res())

@StringRes
internal fun DesktopWatchProblem.res(): Int = when (this) {
    DesktopWatchProblem.STOPPED_BY_USER -> R.string.desktop_watch_stopped
    DesktopWatchProblem.RELEASED_BACKGROUND -> R.string.desktop_stream_released_background
    DesktopWatchProblem.RELEASED_ON_PAGE_LEAVE -> R.string.desktop_stream_released_on_leave
    DesktopWatchProblem.WATCH_CANCELLED -> R.string.desktop_problem_watch_cancelled
    DesktopWatchProblem.TICKET_REQUEST_FAILED -> R.string.desktop_problem_ticket_request_failed
    DesktopWatchProblem.STREAM_CONNECT_FAILED -> R.string.desktop_problem_stream_connect_failed
    DesktopWatchProblem.RFB_PROTOCOL_ERROR -> R.string.desktop_problem_rfb_protocol_error
    DesktopWatchProblem.STREAM_CLOSED_BY_PEER -> R.string.desktop_problem_stream_closed_by_peer
    DesktopWatchProblem.RELAY_MUX_OFFLINE -> R.string.desktop_problem_relay_mux_offline
    DesktopWatchProblem.OFFLINE_TICKET_UNAVAILABLE -> R.string.desktop_problem_offline_ticket_unavailable
    DesktopWatchProblem.STREAM_OPENER_MISSING -> R.string.desktop_problem_stream_opener_missing
}

/**
 * What to do next about how watching a desktop ended (`INV-2585`): nothing when nothing failed,
 * otherwise one line — and the card it stands on offers to watch again. What could not be reached
 * or asked for begins with the Mac's own connection; what did not go through this time is tried
 * again; what broke on the way is picked up by a fresh watch.
 */
@StringRes
internal fun DesktopWatchProblem.nextStepRes(): Int? = when (this) {
    DesktopWatchProblem.RELAY_MUX_OFFLINE, DesktopWatchProblem.OFFLINE_TICKET_UNAVAILABLE ->
        R.string.desktop_next_step_connection
    DesktopWatchProblem.TICKET_REQUEST_FAILED, DesktopWatchProblem.STREAM_CONNECT_FAILED,
    DesktopWatchProblem.STREAM_OPENER_MISSING, DesktopWatchProblem.WATCH_CANCELLED,
        -> R.string.desktop_next_step_try_again
    DesktopWatchProblem.RFB_PROTOCOL_ERROR, DesktopWatchProblem.STREAM_CLOSED_BY_PEER ->
        R.string.desktop_next_step_watch_again
    DesktopWatchProblem.STOPPED_BY_USER, DesktopWatchProblem.RELEASED_BACKGROUND, DesktopWatchProblem.RELEASED_ON_PAGE_LEAVE -> null
}

/** Whether watching ended because something failed, and not because it was stopped or put away. */
internal val DesktopWatchProblem.failed: Boolean get() = nextStepRes() != null

/** The next step for how watching a desktop ended, as the Compose UI reads it; nothing when nothing failed. */
@Composable
fun DesktopWatchProblem.nextStep(): String? = nextStepRes()?.let { stringResource(it) }

/** The sentence for why the personal Mac session cannot be used, as the Compose UI reads it. */
@Composable
fun MacSessionProblem.text(): String = stringResource(res())

/** The sentence for why the personal Mac session cannot be used, outside Compose. */
fun MacSessionProblem.text(context: Context): String = context.getString(res())

@StringRes
internal fun MacSessionProblem.res(): Int = when (this) {
    MacSessionProblem.MAC_DISCONNECTED -> R.string.mac_problem_disconnected
    MacSessionProblem.PAIRING_CREDENTIAL_LOST -> R.string.mac_problem_pairing_credential_lost
}
