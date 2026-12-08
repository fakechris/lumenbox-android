package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.conversation.MainConversations
import com.lumenopen.lumenbox.roster.ConversationSelectionRules
import com.lumenopen.lumenbox.roster.RosterRow

/** What a tap on an agent of the roster does next (`INV-2760`). */
internal sealed interface AgentTap {
    /** Opens the agent's main conversation. */
    data class Open(val conversationId: String) : AgentTap

    /** The agent is known to have no main conversation: the new-conversation flow opens with the agent chosen. */
    data object StartNew : AgentTap

    /** Whether the agent has one is not known — its lookup was never finished. It is made now. */
    data object LookUpAgain : AgentTap

    /** The lookup was made again and still could not be finished: said, and nothing is offered. */
    data object SayNotLookedUp : AgentTap
}

/**
 * The rule for a tap on an agent of the roster. [unresolved]: the agents whose lookup of a main
 * conversation was never finished — the installation did not answer, or the pages ran out. Such
 * an agent is neither known to have one nor known to have none, so offering to start one would be
 * a guess: it is looked up first. [lookup] is that lookup, once made; the row's
 * `mainConversationId` is read again from what the lookup kept.
 */
internal fun nextAgentTap(row: RosterRow, unresolved: Set<String>, lookup: MainConversations? = null): AgentTap {
    if (lookup != null) {
        val found = lookup.main[row.agentId]?.id ?: row.mainConversationId
        return when {
            found != null -> AgentTap.Open(found)
            row.agentId in lookup.unresolved -> AgentTap.SayNotLookedUp
            else -> AgentTap.StartNew
        }
    }
    ConversationSelectionRules.afterAgentTapped(row, null)?.let { return AgentTap.Open(it.conversationId) }
    return if (row.agentId in unresolved) AgentTap.LookUpAgain else AgentTap.StartNew
}
