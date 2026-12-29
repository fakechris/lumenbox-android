package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.generated.models.Routine
import com.lumenopen.lumenbox.inbox.WorkspaceActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun WorkspaceDialog(title: String, close: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.shell_close)) } },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) { content() }
        },
    )
}

@Composable
internal fun <T : Any> LiveRead(
    target: Any?,
    onAccessRemoved: (() -> Unit)?,
    load: suspend () -> T,
    content: @Composable (T) -> Unit,
) {
    var retry by remember { mutableIntStateOf(0) }
    var data by remember(target, retry) { mutableStateOf<T?>(null) }
    var failed by remember(target, retry) { mutableStateOf(false) }
    LaunchedEffect(target, retry) {
        try {
            data = load()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            failed = true
            if (error is ApiEnvelopeException && error.envelope.isAccessRemoved) onAccessRemoved?.invoke()
        }
    }
    when {
        failed -> {
            Text(stringResource(R.string.parity_read_failed))
            TextButton(onClick = { retry++ }) { Text(stringResource(R.string.management_refresh)) }
        }
        data == null -> LinearProgressIndicator()
        else -> content(requireNotNull(data))
    }
}

@Composable
internal fun ConfirmAction(
    label: String,
    message: String,
    onAccessRemoved: (() -> Unit)?,
    action: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    OutlinedButton(enabled = !busy, onClick = { asking = true }) { Text(label) }
    if (busy) LinearProgressIndicator()
    if (failed) Text(stringResource(R.string.parity_action_failed), color = MaterialTheme.colorScheme.error)
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(label) },
        text = { Text(message, modifier = Modifier.verticalScroll(rememberScrollState())) },
        dismissButton = {
            TextButton(onClick = { asking = false }) { Text(stringResource(R.string.pairing_cancel)) }
        },
        confirmButton = {
            Button(onClick = {
                asking = false
                failed = false
                busy = true
                scope.launch {
                    try {
                        action()
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        failed = true
                        if (error is ApiEnvelopeException && error.envelope.isAccessRemoved) onAccessRemoved?.invoke()
                    } finally {
                        busy = false
                    }
                }
            }) { Text(label) }
        },
    )
}

@Composable
internal fun ConversationControls(
    api: WorkspaceActions,
    conversationId: String,
    agentId: String?,
    onAccessRemoved: (() -> Unit)?,
    close: () -> Unit,
) {
    var revision by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<String?>(null) }
    WorkspaceDialog(stringResource(R.string.parity_controls), close) {
        LiveRead(revision, onAccessRemoved, { api.me() }) { me ->
            val scopes = me.credential.scopes
            if (agentId != null && me.role == "admin" && "work:decide" in scopes && "agents:read" in scopes) {
                LiveRead(agentId, onAccessRemoved, { api.agent(agentId) }) { agent ->
                    Text(agent.name, style = MaterialTheme.typography.titleMedium)
                    val resume = agent.pause != null
                    agent.pause?.let {
                        Text(stringResource(R.string.parity_paused_by, it.by))
                        it.reason?.let { reason -> Text(reason) }
                    }
                    ConfirmAction(
                        stringResource(if (resume) R.string.parity_resume else R.string.parity_pause),
                        stringResource(if (resume) R.string.parity_resume_info else R.string.parity_pause_info, agent.name),
                        onAccessRemoved,
                    ) {
                        val result = api.changePause(agent.id, resume)
                        check(result.agentId == agent.id && result.paused != resume)
                        revision++
                    }
                }
            }
            HorizontalDivider()
            Text(stringResource(R.string.parity_forks), style = MaterialTheme.typography.titleMedium)
            LiveRead(conversationId, onAccessRemoved, { api.forks(conversationId) }) { list ->
                if (list.items.isEmpty()) Text(stringResource(R.string.parity_no_forks))
                list.items.forEach { row ->
                    key(row.id) {
                        TextButton(onClick = { selected = if (selected == row.id) null else row.id }) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(row.title)
                                Text(
                                    workspaceLabel(row.status) + " · " + workspaceMoment(row.updatedAt.toString()),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        if (selected == row.id) LiveRead(row.id, onAccessRemoved, { api.fork(row.id) }) { fork ->
                            if (fork.brief != row.title) Text(fork.brief)
                            listOfNotNull(fork.reason, fork.waitingFor, fork.activity, fork.handover?.doneWhen).forEach { Text(it) }
                            fork.steps.orEmpty().sortedByDescending { it.at.toInstant() }.forEach {
                                Text(listOfNotNull(workspaceMoment(it.at.toString()), workspaceLabel(it.event), it.detail).joinToString(" · "))
                            }
                            if (fork.parentConversationId == conversationId && fork.id == row.id &&
                                me.role in setOf("admin", "driver") && "chat:write" in scopes &&
                                fork.status in setOf("running", "waiting")
                            ) {
                                ConfirmAction(
                                    stringResource(R.string.parity_stop_fork),
                                    stringResource(R.string.parity_stop_fork_info, fork.title),
                                    onAccessRemoved,
                                ) {
                                    val ack = api.stopFork(fork.id)
                                    check(ack.id == fork.id && ack.status == "cancelled")
                                    revision++
                                }
                            }
                        }
                    }
                }
            }
        }
        TextButton(onClick = { revision++ }) { Text(stringResource(R.string.management_refresh)) }
    }
}

@Composable
internal fun ConversationRoutines(
    api: WorkspaceActions,
    agentId: String?,
    onAccessRemoved: (() -> Unit)?,
    close: () -> Unit,
) {
    var history by remember(api, agentId) { mutableStateOf<String?>(null) }
    WorkspaceDialog(stringResource(R.string.conversation_routines), close) {
        LiveRead(api, onAccessRemoved, { api.routines() }) { page ->
            if (page.items.isEmpty()) Text(stringResource(R.string.management_automations_empty))
            val ordered = page.items.sortedWith(
                compareByDescending<Routine> { agentId != null && it.agentId == agentId }
                    .thenByDescending { it.lastRunAt?.toInstant() },
            )
            ordered.forEach { routine ->
                TextButton(onClick = { history = routine.id }) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(routine.name, style = MaterialTheme.typography.titleSmall)
                        Text(listOfNotNull(routine.agentName, routine.described, routine.timezone).joinToString(" · "))
                        val hold = routine.hold
                        when {
                            routine.running -> Text(stringResource(R.string.parity_status_running))
                            hold != null -> Text(stringResource(R.string.parity_held, hold.reason))
                            !routine.enabled -> Text(stringResource(R.string.routine_paused))
                            else -> routine.nextRunAt?.let {
                                Text(stringResource(R.string.management_next_run, workspaceMoment(it.toString())))
                            }
                        }
                        routine.lastRunAt?.let {
                            Text(stringResource(R.string.parity_last_run, workspaceMoment(it.toString())))
                        }
                        Text(stringResource(R.string.parity_history))
                    }
                }
                HorizontalDivider()
            }
        }
    }
    history?.let { id ->
        AutomationHistory(api, id, onAccessRemoved, openChat = {}) { history = null }
    }
}

@Composable
internal fun AutomationHistory(
    api: WorkspaceActions,
    routineId: String?,
    onAccessRemoved: (() -> Unit)?,
    openChat: (String) -> Unit,
    close: () -> Unit,
) {
    var transcript by remember(api, routineId) { mutableStateOf<String?>(null) }
    val title = stringResource(if (routineId == null) R.string.parity_events else R.string.parity_history)
    WorkspaceDialog(title, close) {
        if (routineId != null) {
            var extended by remember(routineId) { mutableStateOf(false) }
            var revision by remember(routineId) { mutableIntStateOf(0) }
            LiveRead(Triple(routineId, extended, revision), onAccessRemoved, { api.runs(routineId, extended) }) { page ->
                TextButton(onClick = { revision++ }) { Text(stringResource(R.string.management_refresh)) }
                page.routineName?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                page.hold?.let { Text(stringResource(R.string.parity_held, it.reason)) }
                page.stall?.let { Text(it.reason); Text(it.wayOut) }
                if (page.items.isEmpty()) Text(stringResource(R.string.parity_empty))
                if (page.items.any { it.outcome == "done" }) Text(stringResource(R.string.parity_done_info))
                page.items.sortedByDescending { it.startedAt.toInstant() }.forEach { run ->
                    HorizontalDivider()
                    Text(
                        listOfNotNull(
                            workspaceLabel(run.outcome),
                            workspaceMoment(run.startedAt.toString()),
                            if (run.manual == true) stringResource(R.string.routine_manual) else null,
                            run.retry?.let { stringResource(R.string.routine_retry, it) },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    run.endedAt?.let { Text(stringResource(R.string.routine_ended, workspaceMoment(it.toString()))) }
                    listOfNotNull(run.reason, run.checkSaid, run.output).distinct().forEach { Text(it) }
                    run.conversationId?.let { id -> ChatLink(id) { transcript = it } }
                }
                if (!extended && page.items.size >= 20) {
                    TextButton(onClick = { extended = true }) { Text(stringResource(R.string.parity_more)) }
                }
            }
        } else {
            var cursor by remember { mutableStateOf<String?>(null) }
            LiveRead(cursor, onAccessRemoved, { api.events(cursor) }) { page ->
                if (page.items.isEmpty()) Text(stringResource(R.string.parity_empty))
                page.items.forEach { event ->
                    HorizontalDivider()
                    Text(listOfNotNull(event.routineName, event.agentName, workspaceMoment(event.at.toString())).joinToString(" · "))
                    Text(workspaceLabel(event.disposition))
                    event.words?.let { Text(it) }
                    event.steps.forEach { Text(listOfNotNull(workspaceMoment(it.at.toString()), workspaceLabel(it.how), it.detail).joinToString(" · ")) }
                    event.conversationId?.let { id ->
                        ChatLink(id) { if (event.routineId != null) transcript = it else openChat(it) }
                    }
                }
                page.nextCursor?.let { next ->
                    TextButton(onClick = { cursor = next }) { Text(stringResource(R.string.parity_older)) }
                }
            }
        }
    }
    transcript?.let { id ->
        RunTranscript(api, id, onAccessRemoved) { transcript = null }
    }
}

// A routine's own thread is not a chat target. Only the stored messages can be read.
@Composable
private fun RunTranscript(api: WorkspaceActions, id: String, onAccessRemoved: (() -> Unit)?, close: () -> Unit) {
    var cursor by remember(id) { mutableStateOf<String?>(null) }
    WorkspaceDialog(stringResource(R.string.parity_transcript), close) {
        LiveRead(cursor, onAccessRemoved, { api.runMessages(id, cursor) }) { page ->
            if (page.items.isEmpty()) Text(stringResource(R.string.parity_empty))
            page.items.forEach { message ->
                val parts = listOfNotNull(message.label, message.text, message.question?.question, message.card?.title) +
                    message.steps.orEmpty() + message.files.orEmpty()
                if (parts.isNotEmpty()) {
                    val role = when (message.kind) {
                        "agent", "teammate" -> R.string.conversation_role_agent
                        "person" -> if (message.from == "routine") R.string.conversation_role_system else R.string.conversation_role_user
                        else -> R.string.conversation_role_system
                    }
                    Text(
                        listOfNotNull(stringResource(role), message.at?.let { workspaceMoment(it.toString()) }).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    parts.forEach { Text(it) }
                }
            }
            page.nextCursor?.let { next ->
                TextButton(onClick = { cursor = next }) { Text(stringResource(R.string.parity_older)) }
            }
        }
    }
}

@Composable
private fun ChatLink(id: String, open: (String) -> Unit) {
    TextButton(onClick = { open(id) }) { Text(stringResource(R.string.parity_open_chat)) }
}

@Composable
internal fun workspaceMoment(at: String): String = LocalFormats.conversationMoment(LocalContext.current, at) ?: at

@Composable
internal fun workspaceLabel(code: String): String = stringResource(
    when (code) {
        "done" -> R.string.parity_status_done
        "partial" -> R.string.parity_status_partial
        "failed" -> R.string.parity_status_failed
        "running" -> R.string.parity_status_running
        "interrupted" -> R.string.parity_status_interrupted
        "skipped" -> R.string.parity_status_skipped
        "unchanged" -> R.string.parity_status_unchanged
        "ended" -> R.string.parity_status_ended
        "observed" -> R.string.parity_status_observed
        "waiting" -> R.string.parity_status_waiting
        "stuck" -> R.string.parity_status_stuck
        "fenced" -> R.string.parity_status_fenced
        "cancelled" -> R.string.parity_status_cancelled
        "dropped" -> R.string.parity_status_dropped
        "spawned" -> R.string.parity_status_spawned
        "started" -> R.string.parity_status_started
        "resumed" -> R.string.parity_status_resumed
        "steered" -> R.string.parity_status_steered
        "reported" -> R.string.parity_status_reported
        "merged" -> R.string.parity_status_merged
        "received" -> R.string.parity_status_received
        "answered" -> R.string.parity_status_answered
        "silent" -> R.string.parity_status_silent
        "accepted" -> R.string.parity_status_accepted
        "delivered" -> R.string.parity_status_delivered
        "lost" -> R.string.parity_status_lost
        "raised" -> R.string.parity_status_raised
        "refused" -> R.string.parity_status_refused
        "allowed" -> R.string.parity_status_allowed
        "denied" -> R.string.parity_status_denied
        "stopped" -> R.string.parity_status_stopped
        "returned" -> R.string.parity_status_returned
        "closed" -> R.string.parity_status_closed
        "lapsed" -> R.string.parity_status_lapsed
        "expired" -> R.string.parity_status_expired
        "withdrawn" -> R.string.parity_status_withdrawn
        "ready" -> R.string.parity_status_ready
        "unreachable" -> R.string.parity_status_unreachable
        "provisioning" -> R.string.parity_status_provisioning
        "detached" -> R.string.parity_status_detached
        "deleting" -> R.string.parity_status_deleting
        "queue" -> R.string.parity_status_queue
        "focus" -> R.string.parity_status_focus
        "capability" -> R.string.parity_status_capability
        "confirmation" -> R.string.parity_status_confirmation
        "dependency" -> R.string.parity_status_dependency
        "plan" -> R.string.parity_status_plan
        "scheduled" -> R.string.parity_status_scheduled
        "handoff" -> R.string.parity_status_handoff
        "execution" -> R.string.parity_status_execution
        "empty_output" -> R.string.parity_status_empty_output
        "model_auth_rejected" -> R.string.parity_status_model_auth_rejected
        "turn-comes" -> R.string.parity_status_turn_comes
        "focus-returns" -> R.string.parity_status_focus_returns
        "tool-available" -> R.string.parity_status_tool_available
        "person-answers" -> R.string.parity_status_person_answers
        "result-arrives" -> R.string.parity_status_result_arrives
        "next-slice" -> R.string.parity_status_next_slice
        "date-arrives" -> R.string.parity_status_date_arrives
        "person-decides" -> R.string.parity_status_person_decides
        "person-asks-again" -> R.string.parity_status_person_asks_again
        "credentials-replaced" -> R.string.parity_status_credentials_replaced
        else -> R.string.parity_status_other
    },
)
