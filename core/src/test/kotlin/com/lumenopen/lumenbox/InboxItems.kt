package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.generated.models.InboxApproval
import com.lumenopen.lumenbox.generated.models.InboxCloseProposal
import com.lumenopen.lumenbox.generated.models.InboxDraft
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.generated.models.InboxQuestion
import com.lumenopen.lumenbox.generated.models.InboxSecret
import java.time.OffsetDateTime

/**
 * Inbox items as the server sends them (`InboxItem`), for tests: an item is made in the contract's
 * shape and read through [InboxDecisionItem.from], never built as a view, because the app never
 * makes one itself either.
 */
private val ASKED_AT: OffsetDateTime = OffsetDateTime.parse("2026-11-28T10:00:00Z")

fun approvalItem(
    id: String = "approval:ap-1",
    title: String = "Allow git push to origin",
    detail: String = title,
    stepUpRequired: Boolean = true,
    actions: List<String> = listOf("allow", "deny"),
    approvalId: String = "ap-1",
    description: String = "git push origin main, in ~/app",
    action: String? = "git push",
    why: String? = "Shipping the fix",
    scopes: List<String> = listOf("once", "session"),
    workId: String? = null,
    agentName: String? = "Nova",
): InboxItem = InboxItem(
    id = id,
    kind = "approval",
    title = title,
    detail = detail,
    decision = true,
    actions = actions,
    stepUpRequired = stepUpRequired,
    workId = workId,
    agentName = agentName,
    approval = InboxApproval(
        id = approvalId,
        description = description,
        scopes = scopes,
        requestedAt = ASKED_AT,
        action = action,
        why = why,
        tier = if (stepUpRequired) "reach" else "self",
    ),
)

fun outboxItem(
    id: String = "outbox:dr-1",
    title: String = "Nova: message to the team",
    detail: String = "Release notes for 2.3",
    kind: String = "message",
    target: String = "#team",
    body: String = "2.3 is out.",
    why: String = "They asked to be told",
    stepUpRequired: Boolean = true,
    actions: List<String> = listOf("approve", "edit", "reject"),
    agentName: String? = "Nova",
): InboxItem = InboxItem(
    id = id,
    kind = "outbox",
    title = title,
    detail = detail,
    decision = true,
    actions = actions,
    stepUpRequired = stepUpRequired,
    agentName = agentName,
    draft = InboxDraft(kind = kind, target = target, body = body, why = why),
)

fun questionItem(
    id: String = "question:q-1",
    title: String = "Target staging or prod?",
    detail: String = "One word is enough.",
    options: List<String> = listOf("staging", "prod"),
    actions: List<String> = listOf("answer"),
    conversationId: String? = "c-1",
    agentName: String? = "Nova",
): InboxItem = InboxItem(
    id = id,
    kind = "question",
    title = title,
    detail = detail,
    decision = true,
    actions = actions,
    stepUpRequired = false,
    conversationId = conversationId,
    agentName = agentName,
    question = InboxQuestion(options = options),
)

fun secretItem(
    id: String = "secret:GITHUB_TOKEN",
    title: String = "Nova asks for a secret: GITHUB_TOKEN",
    detail: String = "To push to the repository",
    name: String = "GITHUB_TOKEN",
    description: String = "A token that may push to the repository",
    actions: List<String> = listOf("save", "dismiss"),
    agentName: String? = "Nova",
): InboxItem = InboxItem(
    id = id,
    kind = "secret",
    title = title,
    detail = detail,
    decision = true,
    actions = actions,
    stepUpRequired = true,
    agentName = agentName,
    secret = InboxSecret(name = name, description = description),
)

fun closeProposalItem(
    id: String = "close-proposal:t-1",
    title: String = "Nova proposes to close: Ship the release",
    detail: String = "Nothing is left to do.",
    workId: String = "w-1",
    actions: List<String> = listOf("done", "keep-open", "put-off", "stop"),
    agentName: String? = "Nova",
): InboxItem = InboxItem(
    id = id,
    kind = "close-proposal",
    title = title,
    detail = detail,
    decision = true,
    actions = actions,
    stepUpRequired = false,
    workId = workId,
    agentName = agentName,
    closeProposal = InboxCloseProposal(by = "Nova", reason = "The work is done"),
)

fun otherItem(
    id: String = "notice-1",
    kind: String = "added-later",
    title: String = "Something new the server does",
    detail: String = "Open it on the page.",
    actions: List<String> = listOf("open-on-page"),
): InboxItem = InboxItem(
    id = id,
    kind = kind,
    title = title,
    detail = detail,
    decision = false,
    actions = actions,
    stepUpRequired = false,
)

fun approvalView(item: InboxItem = approvalItem()): InboxDecisionItem.ToolApproval =
    InboxDecisionItem.from(item) as InboxDecisionItem.ToolApproval

fun questionView(item: InboxItem = questionItem()): InboxDecisionItem.Question =
    InboxDecisionItem.from(item) as InboxDecisionItem.Question

fun outboxView(item: InboxItem = outboxItem()): InboxDecisionItem.OutboxDraft =
    InboxDecisionItem.from(item) as InboxDecisionItem.OutboxDraft

fun secretView(item: InboxItem = secretItem()): InboxDecisionItem.SecretPrompt =
    InboxDecisionItem.from(item) as InboxDecisionItem.SecretPrompt

fun closeProposalView(item: InboxItem = closeProposalItem()): InboxDecisionItem.CloseProposal =
    InboxDecisionItem.from(item) as InboxDecisionItem.CloseProposal
