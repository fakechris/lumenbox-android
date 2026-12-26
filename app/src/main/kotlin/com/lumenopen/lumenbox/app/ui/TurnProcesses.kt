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
