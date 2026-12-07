package com.lumenopen.lumenbox.app.words

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.me.ConnectionStatus
import com.lumenopen.lumenbox.me.NotificationStage
import com.lumenopen.lumenbox.me.StageFix
import com.lumenopen.lumenbox.me.StageVerdict
import com.lumenopen.lumenbox.me.TextSize
import com.lumenopen.lumenbox.me.ThemeMode
import com.lumenopen.lumenbox.storage.InstallationConnection

/**
 * The words for what the 「我」 tab names with a code (`INV-2763`): core hands over a
 * [ConnectionStatus], a [NotificationStage], a [StageVerdict], a [StageFix], a [ThemeMode] or a
 * [TextSize], and this file is the one place that turns it into a sentence from the resources, in
 * the default language and in Chinese. Both readers — the `@Composable` one and the plain one — go
 * through the same mapping, so no code can be translated two ways. There is no "connection failed":
 * every status says what is the case, and what to do about it.
 */

/**
 * The sentence a connection status stands for, with the installation's own words filled in where
 * they belong: [macName] names a personal Mac by its own name (the phone is another device), and
 * [lastSeenText] is the last-seen time already written for a person, or `null` when none is known.
 */
internal fun ConnectionStatus.resAndArgs(
    kind: InstallationConnection.Kind,
    macName: String,
    lastSeenText: String?,
): Pair<Int, Array<Any>> = when (this) {
    ConnectionStatus.Direct ->
        if (kind == InstallationConnection.Kind.ORGANISATION) {
            R.string.me_status_connected_org to emptyArray()
        } else {
            R.string.me_status_direct to emptyArray()
        }
    ConnectionStatus.Relay ->
        if (kind == InstallationConnection.Kind.ORGANISATION) {
            R.string.me_status_connected_org to emptyArray()
        } else {
            R.string.me_status_relay to emptyArray()
        }
    ConnectionStatus.Reconnecting -> R.string.me_status_reconnecting to emptyArray()
    is ConnectionStatus.MacAsleep ->
        if (lastSeenText == null) {
            R.string.me_status_mac_asleep to arrayOf<Any>(macName)
        } else {
            R.string.me_status_mac_asleep_last_seen to arrayOf<Any>(macName, lastSeenText)
        }
    is ConnectionStatus.Away ->
        if (lastSeenText == null) {
            R.string.me_status_away_ever to emptyArray()
        } else {
            R.string.me_status_away_last_seen to arrayOf<Any>(lastSeenText)
        }
    ConnectionStatus.Pairing -> R.string.me_status_pairing to emptyArray()
    ConnectionStatus.SignInExpired -> R.string.me_status_sign_in_expired to emptyArray()
    ConnectionStatus.ServerUnreachable -> R.string.me_status_server_unreachable to emptyArray()
    ConnectionStatus.UntrustedCertificate -> R.string.me_status_untrusted_certificate to emptyArray()
    ConnectionStatus.NotSetUp ->
        if (kind == InstallationConnection.Kind.PERSONAL_MAC) {
            R.string.me_status_not_paired to emptyArray()
        } else {
            R.string.me_status_not_signed_in to emptyArray()
        }
}

/** The sentence for this connection status, inside composition. */
@Composable
fun ConnectionStatus.sentence(
    kind: InstallationConnection.Kind,
    macName: String,
    lastSeenText: String?,
): String {
    val (id, args) = resAndArgs(kind, macName, lastSeenText)
    return if (args.isEmpty()) stringResource(id) else stringResource(id, *args)
}

/** The sentence for this connection status, outside composition (a test, a banner). */
fun ConnectionStatus.sentence(
    context: Context,
    kind: InstallationConnection.Kind,
    macName: String,
    lastSeenText: String?,
): String {
    val (id, args) = resAndArgs(kind, macName, lastSeenText)
    return if (args.isEmpty()) context.getString(id) else context.getString(id, *args)
}

/** The link's name in 「为什么没收到通知」: one per stage. */
internal fun NotificationStage.nameRes(): Int = when (this) {
    NotificationStage.SYSTEM_PERMISSION -> R.string.me_stage_system_permission
    NotificationStage.PUSH_TOKEN -> R.string.me_stage_push_token
    NotificationStage.TOLD_INSTALLATION -> R.string.me_stage_told_installation
    NotificationStage.LEVEL -> R.string.me_stage_level
    NotificationStage.QUIET_HOURS -> R.string.me_stage_quiet_hours
    NotificationStage.FOCUS_MODE -> R.string.me_stage_focus_mode
    NotificationStage.INSTALLATION_REACHABLE -> R.string.me_stage_installation_reachable
}

/** The one sentence about the link, the same whatever its verdict is. */
internal fun NotificationStage.sentenceRes(): Int = when (this) {
    NotificationStage.SYSTEM_PERMISSION -> R.string.me_stage_system_permission_sentence
    NotificationStage.PUSH_TOKEN -> R.string.me_stage_push_token_sentence
    NotificationStage.TOLD_INSTALLATION -> R.string.me_stage_told_installation_sentence
    NotificationStage.LEVEL -> R.string.me_stage_level_sentence
    NotificationStage.QUIET_HOURS -> R.string.me_stage_quiet_hours_sentence
    NotificationStage.FOCUS_MODE -> R.string.me_stage_focus_mode_sentence
    NotificationStage.INSTALLATION_REACHABLE -> R.string.me_stage_installation_reachable_sentence
}

/** The word for what a row says of its link. */
internal fun StageVerdict.labelRes(): Int = when (this) {
    StageVerdict.PASSES -> R.string.me_verdict_passes
    StageVerdict.BLOCKED_HERE -> R.string.me_verdict_blocked_here
    StageVerdict.CANNOT_SEE -> R.string.me_verdict_cannot_see
}

/**
 * What can be done about a link that does not pass, as a button's words — `null` for [StageFix.NONE]
 * (there is nothing to do) and for the two whose fix is a sentence saying what to do, read with
 * [fixSentenceRes].
 */
internal fun StageFix.buttonRes(): Int? = when (this) {
    StageFix.NONE -> null
    StageFix.OPEN_SYSTEM_NOTIFICATION_SETTINGS -> R.string.me_fix_open_notification_settings
    StageFix.OPEN_FOCUS_SETTINGS -> R.string.me_fix_open_focus_settings
    StageFix.TELL_THE_INSTALLATION_AGAIN -> R.string.me_fix_tell_again
    StageFix.TURN_THE_LEVEL_ON -> R.string.me_fix_turn_level_on
    StageFix.END_QUIET_HOURS -> null
    StageFix.CONNECT_TO_THE_INSTALLATION -> null
}

/** The sentence that says what to do, for the fixes that are words and not a button; `null` for the rest. */
internal fun StageFix.sentenceRes(): Int? = when (this) {
    StageFix.END_QUIET_HOURS -> R.string.me_fix_end_quiet_hours
    StageFix.CONNECT_TO_THE_INSTALLATION -> R.string.me_fix_connect
    else -> null
}

/** The theme's name beside its chip. */
internal fun ThemeMode.labelRes(): Int = when (this) {
    ThemeMode.SYSTEM -> R.string.me_theme_system
    ThemeMode.LIGHT -> R.string.me_theme_light
    ThemeMode.DARK -> R.string.me_theme_dark
}

/** The text size's name beside its chip. */
internal fun TextSize.labelRes(): Int = when (this) {
    TextSize.STANDARD -> R.string.me_text_size_standard
    TextSize.LARGE -> R.string.me_text_size_large
    TextSize.EXTRA_LARGE -> R.string.me_text_size_extra_large
}
