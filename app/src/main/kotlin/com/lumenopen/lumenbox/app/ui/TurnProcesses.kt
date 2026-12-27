package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ProcessDisclosurePill
import com.lumenopen.lumenbox.conversation.VirtualizedChatTimelineItem
import com.lumenopen.lumenbox.conversation.ToolTimelineEntry
import com.lumenopen.lumenbox.conversation.ToolRunStatus
import com.lumenopen.lumenbox.contract.OpenEnum

internal fun ToolTimelineEntry.alwaysVisible(): Boolean {
    val value = (status as? OpenEnum.Known)?.value
    return value == ToolRunStatus.FAILED || value == ToolRunStatus.AWAITING_APPROVAL
}

internal fun ProcessDisclosurePill.canCollapse() =
    !thinkingText.isNullOrBlank() || toolCalls.any { !it.alwaysVisible() }

internal class TurnProcesses(val key: String, val pills: List<ProcessDisclosurePill>) {
    private val initiallyOpen = pills.any { it.defaultExpanded }

    fun folded(choices: Map<String, Boolean>) = !(choices[key] ?: initiallyOpen)

    fun expanded(pill: ProcessDisclosurePill, choices: Map<String, Boolean>) =
        choices[pill.id] ?: choices[key] ?: pill.defaultExpanded

    fun toggle(choices: Map<String, Boolean>, expand: Boolean) = HashMap(choices).apply {
        put(key, expand)
        pills.forEach { remove(it.id) }
    }
}

// History has no turn IDs. Never infer a start from a partial page or join a live draft by proximity.
internal fun processTurns(
    messages: List<CommittedMessage>,
    items: List<VirtualizedChatTimelineItem>,
): Map<String, TurnProcesses> {
    val byMessage = items.filterIsInstance<VirtualizedChatTimelineItem.CommittedTurnItem>()
        .associate { it.message.id to it.processPill }
    val groups = mutableMapOf<String, MutableList<ProcessDisclosurePill>>()
    var start: CommittedMessage? = null
    // Read boundaries even for unsupported messages omitted from the rendered timeline.
    for (message in messages) {
        if (message.conversationId != start?.conversationId) start = null
        when {
            message.pendingSend -> start = null
            message.kind == "person" || message.kind == "notice" -> start = message
            message.kind in processTurnKinds -> {
                val owner = start ?: continue
                val pill = byMessage[message.id] ?: continue
                if (!pill.canCollapse()) continue
                groups.getOrPut(owner.id) { mutableListOf() }.add(pill)
            }
            else -> start = null
        }
    }
    return buildMap {
        for ((id, pills) in groups) {
            if (pills.size < 2) continue
            val turn = TurnProcesses("turn:$id", pills)
            pills.forEach { put(it.id, turn) }
        }
    }
}

private val processTurnKinds = setOf("agent", "steps", "card", "question")

internal fun visibleTurnItems(
    items: List<VirtualizedChatTimelineItem>,
    turns: Map<String, TurnProcesses>,
    choices: Map<String, Boolean>,
): List<VirtualizedChatTimelineItem> = items.filterNot { item ->
    if (item !is VirtualizedChatTimelineItem.CommittedTurnItem) return@filterNot false
    val pill = item.processPill ?: return@filterNot false
    val turn = turns[pill.id] ?: return@filterNot false
    val message = item.message
    // The first row owns the control and stays keyed in place across both transitions.
    turn.pills.first().id != pill.id && turn.folded(choices) &&
        message.text.isBlank() && message.question.isNullOrBlank() &&
        message.cards.isEmpty() && message.attachments.isEmpty() && message.deliverableIds.isEmpty() &&
        pill.toolCalls.none { it.alwaysVisible() }
}
