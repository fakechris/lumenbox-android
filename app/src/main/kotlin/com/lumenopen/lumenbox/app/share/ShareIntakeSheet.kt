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
import com.lumenopen.lumenbox.app.words.text
import com.lumenopen.lumenbox.share.ShareDraft
import com.lumenopen.lumenbox.share.ShareLimits
import com.lumenopen.lumenbox.share.ShareRejection
import com.lumenopen.lumenbox.share.ShareSendException
import com.lumenopen.lumenbox.share.ShareSendProblem
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the sheet has found once it looked: still looking, nowhere to send, or where and what. */
internal sealed interface ShareStage {
    data object Looking : ShareStage

    /** No installation is on this phone, so there is nowhere a share could go. */
    data object NotConnected : ShareStage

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
 * caller's ([onSend] answers whether the share waits for a connection); the sheet says how it
 * went and closes. Made again under the person — the phone turned — it comes back with what was
 * picked and written; made again under its send, it closes and lets that send finish.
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
    onSend: suspend (ShareChoice, String) -> Boolean,
    onLookAgain: () -> Unit = {},
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Set as the send starts. A sheet that comes back with it set — made again under its send —
    // closes: that send runs to its end and says how it went, and the same share is not sent
    // twice. One whose send starts in it stays, of course, until that send says how it went.
    val sendStarted = rememberSaveable { mutableStateOf(false) }
    val startedHere = remember { AtomicBoolean(false) }
    LaunchedEffect(Unit) {
        if (sendStarted.value && !startedHere.get()) onDone()
    }
    // What was picked and written, whether a send is going and what it said are the sheet's, not
    // the pane's. The pane with somewhere to send is gone while the app lock covers the sheet, and
    // made anew when the sheet is uncovered: it comes back to all of it as it was — and still
    // under a send that has not ended, which is not started a second time.
    var kept by rememberSaveable(stateSaver = shareIntakeFormSaver) { mutableStateOf<ShareIntakeForm?>(null) }
    val sending = remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<ShareSendProblem?>(null) }
    // Whether the sheet is still there to tell it in. A send is one step and goes to its end
    // though the sheet goes away under it; what came of it is then said out loud instead.
    val showing = remember { AtomicBoolean(true) }
    DisposableEffect(Unit) {
        onDispose { showing.set(false) }
    }
    val startSend: (ShareStage.Ready, ShareChoice, String) -> Unit = { ready, choice, message ->
        sending.value = true
        startedHere.set(true)
        sendStarted.value = true
        scope.launch {
            // One step, to its end: though the sheet goes away under it — the phone turned, the
            // sheet dismissed — what was pressed for is finished and said out loud, and is never
            // left half in the outbox.
            withContext(NonCancellable) {
                try {
                    val waiting = onSend(choice, message)
                    // A toast, and the leaving it announces, belong to the main thread whatever
                    // thread the send came back on.
                    withContext(Dispatchers.Main.immediate) {
                        Toast.makeText(
                            context,
                            context.getString(if (waiting) R.string.share_queued else R.string.share_sent, choice.name),
                            Toast.LENGTH_LONG,
                        ).show()
                        onDone()
                    }
                } catch (err: ShareSendException) {
                    withContext(Dispatchers.Main.immediate) {
                        // Kept for the pane, there or when it comes back. Nobody is left to show it
                        // in — the sheet is gone: it is said out loud. And a place that became one
                        // others can read is looked at again: its places as they are now say so.
                        problem = err.problem
                        if (err.problem == ShareSendProblem.OTHERS_CAN_READ_NOW) onLookAgain()
                        if (!showing.get()) {
                            Toast.makeText(context, err.problem.text(context), Toast.LENGTH_LONG).show()
                        }
                    }
                } finally {
                    sending.value = false
                }
            }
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
                stage is ShareStage.Ready -> ReadyPane(stage, kept, sending.value, problem, onKept = { kept = it }, onProblem = { problem = it }) { choice, message -> startSend(stage, choice, message) }
            }
        }
    }
}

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

/**
 * The sheet with somewhere to send. What was picked and written, whether a send is going and what
 * a send said are handed in — they are the sheet's, and outlast this pane, which is gone while the
 * app lock covers the sheet.
 */
@Composable
private fun ReadyPane(
    ready: ShareStage.Ready,
    kept: ShareIntakeForm?,
    sending: Boolean,
    problem: ShareSendProblem?,
    onKept: (ShareIntakeForm) -> Unit,
    onProblem: (ShareSendProblem?) -> Unit,
    onSend: (ShareChoice, String) -> Unit,
) {
    val context = LocalContext.current
    // The place picked is taken from the places as they are now: one that is no longer there is
    // picked no more, the words stay.
    val form = kept?.withChoicesFrom(ready.targets) ?: ShareIntakeForm()
    SharePreview(ready.draft)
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
        enabled = form.canSend(ready.draft.isEmpty) && !sending,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("share-send"),
    ) {
        Text(stringResource(R.string.share_send))
    }
}

/** What is going: the text, the files by name, and what was left out with the reason. */
@Composable
private fun SharePreview(draft: ShareDraft) {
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
        ShareRejections(draft.rejections)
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
