package com.lumenopen.lumenbox.app.share

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.ui.MainConversationAudienceNotice
import com.lumenopen.lumenbox.app.ui.OutboxNotCarriedNotice
import com.lumenopen.lumenbox.app.words.text
import com.lumenopen.lumenbox.share.ShareDraft
import com.lumenopen.lumenbox.share.ShareLimits
import com.lumenopen.lumenbox.share.ShareRejection
import com.lumenopen.lumenbox.share.ShareSendProblem
import kotlinx.coroutines.launch

/** What the sheet has found once it looked: still looking, nowhere to send, or where and what. */
internal sealed interface ShareStage {
    data object Looking : ShareStage

    /** No installation is on this phone, so there is nowhere a share could go. */
    data object NotConnected : ShareStage

    /** There is an installation, and what this phone has of where a share may go would not be read. */
    data object NotRead : ShareStage

    class Ready(
        val connectionId: String,
        val targets: ShareTargets,
        val draft: ShareDraft,
    ) : ShareStage
}

/**
 * The sheet another app's share opens in (`INV-2276`): what was shared, where it may go, a line
 * to add under it, and the send. It shows nothing of this phone — not who is on it, not what was
 * shared — while the app is locked; the credential is asked first. The send itself is the
 * caller's ([onSend] says what the send came to); the sheet says how it went and closes. A send
 * saved whose outbox WorkManager would not take the asking to carry is not closed over: the sheet
 * stays, says so, and asks again on the person's word ([onCarryAgain], `INV-2955`). Made again
 * under the person — the phone turned — it comes back with what was
 * picked and written, and with its send as it stands: going still, and no second one started; or
 * come back not sent, and why, there to be seen. What came of a send is said with the name of where
 * it went only while the sheet is not covered by the app lock.
 *
 * A send that found the place picked to be one others can read, which the sheet had not said, stages
 * nothing ([onLookAgain] is told, and the places come again as they are): the sheet says why, and
 * says who reads where it goes, and the person sends again.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun ShareIntakeSheet(
    stage: ShareStage,
    locked: Boolean,
    onUnlock: suspend () -> Boolean,
    onOpenApp: () -> Unit,
    onSend: suspend (ShareChoice, String) -> ShareSent,
    onCarryAgain: suspend (String) -> Boolean,
    onLookAgain: () -> Unit = {},
    onRetry: () -> Unit = {},
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    // The send is the activity's, not this sheet's (`ShareSendAttempt`): it outlives the sheet's
    // being made again. This sheet tells it whether it is there to show in.
    val attempt = shareSendAttempt(context)
    DisposableEffect(attempt) {
        attempt.sheetUp()
        onDispose { attempt.sheetGone() }
    }
    // What was picked and written is the sheet's, not the pane's. The pane with somewhere to send is
    // gone while the app lock covers the sheet, and made anew when the sheet is uncovered: it comes
    // back to all of it as it was.
    var kept by rememberSaveable(stateSaver = shareIntakeFormSaver) { mutableStateOf<ShareIntakeForm?>(null) }
    // Whether all of what was left out is said, or a few. The sheet's too: the pane goes away under the lock.
    var allOfWhatWasLeftOut by rememberSaveable { mutableStateOf(false) }
    val cameOfIt = attempt.state
    // What came of the send is told as it comes — once, and to the sheet that is up for it.
    LaunchedEffect(cameOfIt) {
        when (val came = cameOfIt) {
            is ShareSendAttempt.State.Went -> {
                // Saved, and WorkManager would not take the asking to carry it (`INV-2955`): the sheet
                // stays, and says so in the pane, where the asking may be made again.
                if (!came.carried) return@LaunchedEffect
                // Not said out loud already by the attempt, with no sheet up to show it in.
                if (!came.saidOutLoud) {
                    // Where it went is named only to a sheet that is not covered. The name is what
                    // the app lock keeps off the sheet, and a toast shows over whatever covers it.
                    val said = when {
                        locked && came.waiting -> context.getString(R.string.share_queued_unnamed)
                        locked -> context.getString(R.string.share_sent_unnamed)
                        came.waiting -> context.getString(R.string.share_queued, came.place)
                        else -> context.getString(R.string.share_sent, came.place)
                    }
                    Toast.makeText(context, said, Toast.LENGTH_LONG).show()
                }
                onDone()
            }
            // A place that is not as the sheet said it was: looked at again in the same breath, and
            // what was wrong is shown where the person can see it, and send again.
            is ShareSendAttempt.State.NotSent -> if (came.problem.looksAgain) onLookAgain()
            ShareSendAttempt.State.Idle, ShareSendAttempt.State.Sending -> Unit
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDone,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.share_title), style = MaterialTheme.typography.titleMedium)
            when {
                locked -> LockedPane(onUnlock)
                stage === ShareStage.Looking -> LookingPane()
                stage === ShareStage.NotConnected -> NotConnectedPane(onOpenApp)
                stage === ShareStage.NotRead -> NotReadPane(onRetry)
                stage is ShareStage.Ready -> ReadyPane(stage, kept, allOfWhatWasLeftOut, cameOfIt == ShareSendAttempt.State.Sending, (cameOfIt as? ShareSendAttempt.State.NotSent)?.problem, onKept = { kept = it }, onProblem = { attempt.seen() }, onAllOfWhatWasLeftOut = { allOfWhatWasLeftOut = it }, notCarried = (cameOfIt as? ShareSendAttempt.State.Went)?.carried == false, onCarryAgain = { attempt.carryAgain(onCarryAgain) }) { choice, message ->
                    attempt.start(choice.name) { onSend(choice, message) }
                }
            }
        }
    }
}

/** Whether the sheet is to look again once a send was not made: the places as they are now say what was not said. */
private val ShareSendProblem.looksAgain: Boolean
    get() = this == ShareSendProblem.OTHERS_CAN_READ_NOW || this == ShareSendProblem.CANNOT_WRITE_THERE

@Composable
private fun LockedPane(onUnlock: suspend () -> Boolean) {
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    Text(stringResource(R.string.share_locked), style = MaterialTheme.typography.bodyMedium)
    Button(
        onClick = {
            asking = true
            scope.launch {
                try {
                    onUnlock()
                } finally {
                    asking = false
                }
            }
        },
        enabled = !asking,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("share-unlock"),
    ) {
        Text(stringResource(R.string.share_unlock))
    }
}

@Composable
private fun LookingPane() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(stringResource(R.string.share_reading), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun NotConnectedPane(onOpenApp: () -> Unit) {
    Text(stringResource(R.string.share_no_installation), style = MaterialTheme.typography.bodyMedium)
    Button(onClick = onOpenApp, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.share_open_app))
    }
}

/** Somewhere to send, as far as this phone can tell, and what it has of that not to be read: said so, with the way to ask again. */
@Composable
private fun NotReadPane(onRetry: () -> Unit) {
    Text(stringResource(R.string.share_not_read), style = MaterialTheme.typography.bodyMedium)
    Button(
        onClick = onRetry,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("share-try-again"),
    ) {
        Text(stringResource(R.string.share_try_again))
    }
}

/**
 * The sheet with somewhere to send. What was picked and written, whether a send is going and what
 * a send said are handed in — they are the sheet's, and outlast this pane, which is gone while the
 * app lock covers the sheet.
 */
@Composable
private fun ReadyPane(
    ready: ShareStage.Ready,
    kept: ShareIntakeForm?,
    allOfWhatWasLeftOut: Boolean,
    sending: Boolean,
    problem: ShareSendProblem?,
    notCarried: Boolean = false,
    onCarryAgain: () -> Unit = {},
    onKept: (ShareIntakeForm) -> Unit,
    onProblem: (ShareSendProblem?) -> Unit,
    onAllOfWhatWasLeftOut: (Boolean) -> Unit,
    onSend: (ShareChoice, String) -> Unit,
) {
    val context = LocalContext.current
    // The place picked is taken from the places as they are now: one that is no longer there is
    // picked no more, the words stay.
    val form = kept?.withChoicesFrom(ready.targets) ?: ShareIntakeForm()
    SharePreview(ready.draft, allOfWhatWasLeftOut, onAllOfWhatWasLeftOut)
    // Saved, and WorkManager would not take the asking to carry it (`INV-2955`): said here, and the
    // asking may be made again.
    if (notCarried) OutboxNotCarriedNotice(onCarryAgain)
    when {
        // Nowhere on this phone a share could go, whatever was shared.
        ready.targets.isEmpty -> {
            Text(stringResource(R.string.share_no_targets), style = MaterialTheme.typography.bodyMedium)
            return
        }
        // Everything that was shared was left out.
        ready.draft.isEmpty -> {
            Text(stringResource(R.string.share_send_problem_nothing_to_share), style = MaterialTheme.typography.bodyMedium)
            return
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ShareKind.entries.forEach { kind ->
            FilterChip(
                selected = form.kind == kind,
                onClick = {
                    onProblem(null)
                    onKept(form.ofKind(kind))
                },
                label = {
                    Text(stringResource(if (kind == ShareKind.AGENT) R.string.share_pick_agent else R.string.share_pick_conversation))
                },
                modifier = Modifier.testTag(if (kind == ShareKind.AGENT) "share-choose-agent" else "share-choose-conversation"),
            )
        }
    }
    ShareChoices(ready.targets.of(form.kind), form.chosen) { choice ->
        onProblem(null)
        onKept(form.choose(choice))
    }
    OutlinedTextField(
        value = form.note,
        onValueChange = { onKept(form.copy(note = it)) },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("share-note"),
        label = { Text(stringResource(R.string.share_note_hint)) },
        minLines = 1,
        maxLines = 4,
    )
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip(
            onClick = { onKept(form.quickNote(context.getString(R.string.share_quick_summarise))) },
            label = { Text(stringResource(R.string.share_quick_summarise)) },
        )
        AssistChip(
            onClick = { onKept(form.quickNote(context.getString(R.string.share_quick_todos))) },
            label = { Text(stringResource(R.string.share_quick_todos)) },
        )
        AssistChip(
            onClick = { onKept(form.quickNote(context.getString(R.string.share_quick_file))) },
            label = { Text(stringResource(R.string.share_quick_file)) },
        )
    }
    problem?.let { refused ->
        Text(refused.text(context), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    // Said where the place was picked and before the send, as the composer says it (`INV-2901`): an
    // organisation's main conversation is read by the other members with access to the agent.
    if (form.chosen?.seenByOtherMembers == true) MainConversationAudienceNotice()
    Button(
        onClick = {
            val choice = form.chosen ?: return@Button
            onSend(choice, form.message(ready.draft.text))
        },
        enabled = form.canSend(ready.draft.isEmpty) && !sending && !notCarried,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("share-send"),
    ) {
        Text(stringResource(R.string.share_send))
    }
}

/** How many of the things left out are said before the rest is asked for. */
private const val LEFT_OUT_SAID_AT_FIRST = 3

/**
 * What is going: the text, the files by name, and what was left out with the reason. A share may
 * hand over hundreds of things, each refused for its own reason: a few are said, and all of them on
 * request. The form is below, and is not to be looked for under a list of hundreds of lines.
 */
@Composable
private fun SharePreview(draft: ShareDraft, allOfWhatWasLeftOut: Boolean, onAllOfWhatWasLeftOut: (Boolean) -> Unit) {
    if (draft.text.isNotBlank()) {
        Text(
            text = draft.text,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 6,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("share-text"),
        )
    }
    if (draft.attachments.isNotEmpty()) {
        val count = draft.attachments.size
        Text(pluralStringResource(R.plurals.share_files, count, count), style = MaterialTheme.typography.labelLarge)
        Text(
            text = draft.attachments.joinToString(", ") { it.fileName },
            style = MaterialTheme.typography.bodySmall,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (draft.rejections.isNotEmpty()) {
        Text(stringResource(R.string.share_left_out), style = MaterialTheme.typography.labelLarge)
        ShareRejections(if (allOfWhatWasLeftOut) draft.rejections else draft.rejections.take(LEFT_OUT_SAID_AT_FIRST))
        if (draft.rejections.size > LEFT_OUT_SAID_AT_FIRST) {
            AssistChip(
                onClick = { onAllOfWhatWasLeftOut(!allOfWhatWasLeftOut) },
                label = {
                    Text(
                        stringResource(
                            if (allOfWhatWasLeftOut) R.string.share_left_out_fewer else R.string.share_left_out_all,
                            draft.rejections.size,
                        )
                    )
                },
                modifier = Modifier.testTag("share-left-out-all"),
            )
        }
    }
}

@Composable
private fun ShareRejections(rejections: List<ShareRejection>) {
    val context = LocalContext.current
    val limits = ShareLimits()
    rejections.forEach { rejection ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterVertically)
                    .size(6.dp)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant, CircleShape),
            )
            Text(rejection.text(context, limits), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The places of one kind, one line each; tapping a line picks it. */
@Composable
private fun ShareChoices(choices: List<ShareChoice>, chosen: ShareChoice?, onChoose: (ShareChoice) -> Unit) {
    if (choices.isEmpty()) {
        Text(stringResource(R.string.share_none_here), style = MaterialTheme.typography.bodySmall)
    }
    choices.forEach { choice ->
        val selected = chosen == choice
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .selectable(selected = selected, role = Role.RadioButton, onClick = { onChoose(choice) })
                .testTag("share-target-${choice.id}")
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null)
            Spacer(Modifier.width(8.dp))
            Text(choice.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
