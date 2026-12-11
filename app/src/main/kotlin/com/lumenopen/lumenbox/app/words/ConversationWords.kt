package com.lumenopen.lumenbox.app.words

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.conversation.ActivitySegment
import com.lumenopen.lumenbox.conversation.ConversationBoardProblem
import com.lumenopen.lumenbox.conversation.LightManagementProblem

/**
 * The words for what the conversation, board and light-management coordinators raise and build
 * (`INV-2764`): core gives the kind, this file gives the words, from
 * `values/conversation_problem_strings.xml` and `values-zh/conversation_problem_strings.xml`.
 * Each kind's resource is chosen here and nowhere else.
 */

/** The resource of each refusal, with the arguments to fill its blanks with, in one place. */
internal fun LightManagementProblem.res(argument: String?): Pair<Int, Array<Any>> = when (this) {
    LightManagementProblem.PRIMARY_AGENT_REQUIRED ->
        R.string.conversation_problem_primary_agent_required to emptyArray()
    LightManagementProblem.FIRST_MESSAGE_REQUIRED ->
        R.string.management_first_message_required to emptyArray()
    LightManagementProblem.CONVERSATION_CREATION_UNSUPPORTED ->
        R.string.conversation_problem_creation_unsupported to emptyArray()
    LightManagementProblem.CONVERSATION_CREATION_UNDELIVERED ->
        R.string.conversation_problem_creation_undelivered to emptyArray()
    LightManagementProblem.ROUTINE_NOT_FOUND ->
        R.string.conversation_problem_routine_not_found to arrayOf(argument.orEmpty())
    LightManagementProblem.ROUTINE_TOGGLE_OFFLINE ->
        R.string.conversation_problem_routine_toggle_offline to emptyArray()
}

fun LightManagementProblem.text(context: Context, argument: String? = null): String {
    val (id, args) = res(argument)
    return if (args.isEmpty()) context.getString(id) else context.getString(id, *args)
}

@Composable
fun LightManagementProblem.text(argument: String? = null): String {
    val (id, args) = res(argument)
    return if (args.isEmpty()) stringResource(id) else stringResource(id, *args)
}

/** The resource of each refusal, in one place; none of these carries an argument. */
@StringRes
internal fun ConversationBoardProblem.res(): Int = when (this) {
    ConversationBoardProblem.MESSAGE_EMPTY -> R.string.conversation_problem_message_empty
    ConversationBoardProblem.MESSAGE_ALREADY_WAITING -> R.string.conversation_problem_message_already_waiting
    ConversationBoardProblem.STOP_NOT_SENT_OFFLINE -> R.string.conversation_problem_stop_not_sent_offline
    ConversationBoardProblem.PREVIEW_LINK_OFFLINE -> R.string.conversation_problem_preview_link_offline
    ConversationBoardProblem.DELIVERABLE_MISSING -> R.string.conversation_problem_deliverable_missing
    ConversationBoardProblem.DELIVERABLE_DOWNLOAD_OFFLINE -> R.string.conversation_problem_deliverable_download_offline
    ConversationBoardProblem.DELIVERABLE_LINK_EXPIRED -> R.string.conversation_problem_deliverable_link_expired
}

fun ConversationBoardProblem.text(context: Context): String = context.getString(res())

@Composable
fun ConversationBoardProblem.text(): String = stringResource(res())

/** One segment's words; a count picks its plural form, and fills its own blank. */
fun ActivitySegment.text(context: Context): String = when (this) {
    is ActivitySegment.Thinking -> context.getString(R.string.conversation_segment_thinking)
    is ActivitySegment.Thought -> seconds
        ?.let { context.getString(R.string.conversation_segment_thought_for, it) }
        ?: context.getString(R.string.conversation_segment_thought_done)
    is ActivitySegment.ToolsAwaitingApproval -> context.resources.getQuantityString(
        R.plurals.conversation_segment_tools_awaiting_approval, count, count,
    )
    is ActivitySegment.ToolRunning -> context.getString(R.string.conversation_segment_tool_running, name, count)
    is ActivitySegment.ToolsRan -> failed
        ?.let { context.resources.getQuantityString(R.plurals.conversation_segment_tools_ran_failed, count, count, it) }
        ?: context.resources.getQuantityString(R.plurals.conversation_segment_tools_ran, count, count)
}

@Composable
fun ActivitySegment.text(): String = when (this) {
    is ActivitySegment.Thinking -> stringResource(R.string.conversation_segment_thinking)
    is ActivitySegment.Thought -> seconds
        ?.let { stringResource(R.string.conversation_segment_thought_for, it) }
        ?: stringResource(R.string.conversation_segment_thought_done)
    is ActivitySegment.ToolsAwaitingApproval -> pluralStringResource(
        R.plurals.conversation_segment_tools_awaiting_approval, count, count,
    )
    is ActivitySegment.ToolRunning -> stringResource(R.string.conversation_segment_tool_running, name, count)
    is ActivitySegment.ToolsRan -> failed
        ?.let { pluralStringResource(R.plurals.conversation_segment_tools_ran_failed, count, count, it) }
        ?: pluralStringResource(R.plurals.conversation_segment_tools_ran, count, count)
}

/** The pill's one-line label: its segments' words, joined as the pill joined them. */
fun List<ActivitySegment>.label(context: Context): String = joinToString(" · ") { it.text(context) }

@Composable
fun List<ActivitySegment>.label(): String = map { it.text() }.joinToString(" · ")
