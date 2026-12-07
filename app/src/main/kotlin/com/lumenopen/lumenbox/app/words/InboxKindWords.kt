package com.lumenopen.lumenbox.app.words

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.conversation.WaitKind
import com.lumenopen.lumenbox.conversation.WorkFilter
import com.lumenopen.lumenbox.inbox.InboxAction
import com.lumenopen.lumenbox.inbox.InboxGroup
import com.lumenopen.lumenbox.inbox.InboxKind
import com.lumenopen.lumenbox.inbox.WorkResolutionKind

/**
 * The words for the grouped 「需要你」 list, the task list and the task detail (`INV-2762`): core
 * gives the kind, the resources give the words — one key per kind or group or decision, resolved
 * through the same mapping the UI reads, as [InboxRefusal.res] does for the refusals.
 */

/** The group's title, as the Compose UI reads it. */
@Composable
fun InboxGroup.text(): String = stringResource(res())

@StringRes
internal fun InboxGroup.res(): Int = when (this) {
    InboxGroup.ANSWER -> R.string.inbox_group_answer
    InboxGroup.APPROVE -> R.string.inbox_group_approve
    InboxGroup.REVIEW -> R.string.inbox_group_review
    InboxGroup.STUCK -> R.string.inbox_group_stuck
    InboxGroup.OTHER -> R.string.inbox_group_other
}

/** The verb a row starts with, by what the item is; `null` when the phone does not know the kind. */
@Composable
fun InboxKind?.verb(): String? = this?.let { stringResource(it.res()) }

@StringRes
internal fun InboxKind.res(): Int = when (this) {
    InboxKind.APPROVAL -> R.string.inbox_kind_approval
    InboxKind.OUTBOX -> R.string.inbox_kind_outbox
    InboxKind.QUESTION -> R.string.inbox_kind_question
    InboxKind.SECRET -> R.string.inbox_kind_secret
    InboxKind.CLOSE_PROPOSAL -> R.string.inbox_kind_close_proposal
    InboxKind.REVIEW -> R.string.inbox_kind_review
    InboxKind.NUDGED -> R.string.inbox_kind_nudged
    InboxKind.REAUTHORIZE -> R.string.inbox_kind_reauthorize
    InboxKind.FLAGGED -> R.string.inbox_kind_flagged
    InboxKind.PAUSED -> R.string.inbox_kind_paused
    InboxKind.ROUTINE_PAUSED -> R.string.inbox_kind_routine_paused
    InboxKind.EXCEPTION -> R.string.inbox_kind_exception
    InboxKind.UNDELIVERABLE -> R.string.inbox_kind_undeliverable
    InboxKind.UNANSWERED -> R.string.inbox_kind_unanswered
    InboxKind.VERIFICATION -> R.string.inbox_kind_verification
    InboxKind.ORG_KNOWLEDGE -> R.string.inbox_kind_org_knowledge
}

/** The task list's filter chips, as the Compose UI reads them. */
@Composable
fun WorkFilter.text(): String = stringResource(res())

@StringRes
internal fun WorkFilter.res(): Int = when (this) {
    WorkFilter.OWES_ME -> R.string.task_filter_owes_me
    WorkFilter.ALL -> R.string.task_filter_all
}

/**
 * What the person owes on a task, as the task list and the detail say it; a kind this client was
 * not built with is shown as the server sent it (`waitKindLabel`).
 */
@Composable
fun WaitKind.text(): String = stringResource(res())

@StringRes
internal fun WaitKind.res(): Int = when (this) {
    WaitKind.QUESTION -> R.string.work_detail_wait_question
    WaitKind.REVIEW -> R.string.work_detail_wait_review
    WaitKind.CLOSE_PROPOSAL -> R.string.work_detail_wait_close_proposal
    WaitKind.REAUTHORIZE -> R.string.work_detail_wait_reauthorize
    WaitKind.FLAGGED -> R.string.work_detail_wait_flagged
    WaitKind.NUDGED -> R.string.work_detail_wait_nudged
    WaitKind.WAITING -> R.string.work_detail_wait_waiting
}

/**
 * The words of the four decisions about work, as the detail's buttons read them (INV-2762). The
 * inbox row's buttons for the same decisions read the inbox's own words, which the need dock's
 * cards read too — the same words for the same button in the list and on the dock.
 */
@StringRes
internal fun WorkResolutionKind.decideRes(): Int = when (this) {
    WorkResolutionKind.COUNT_AS_DONE -> R.string.work_detail_decide_done
    WorkResolutionKind.KEEP_OPEN -> R.string.work_detail_decide_keep_open
    WorkResolutionKind.PUT_OFF -> R.string.work_detail_decide_put_off
    WorkResolutionKind.STOP -> R.string.work_detail_decide_stop
}

/** A decision's words, as the task detail's buttons read them. */
@Composable
fun WorkResolutionKind.decideText(): String = stringResource(decideRes())

/**
 * The words of a row's button for the actions that carry no words of their own yet (INV-2762):
 * putting a notice aside as read, and rewriting a draft where it stands. The other actions are
 * named by their own flow's words (`inbox_allow_once`, `inbox_confirm_sending`, …), and ANSWER's
 * words live with the answer field.
 */
@Composable
fun InboxAction.buttonTextOrNull(): String? = when (this) {
    InboxAction.DISMISS -> stringResource(R.string.inbox_row_dismiss)
    InboxAction.EDIT -> stringResource(R.string.inbox_row_edit_draft)
    else -> null
}
