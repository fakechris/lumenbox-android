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

    /** The lookup could not be finished, and cannot be now either: said, and nothing is offered. */
    data object SayNotLookedUp : AgentTap
}

/**
 * The rule for a tap on an agent of the roster. [unresolved]: the agents whose main conversation
 * is not known either way — the list was not read to its end, a lookup was never finished. Such
 * an agent may well have one, so offering to start one would be a guess: it is looked up first
 * ([canLookUp]), or, where no lookup can be made (offline), said so. [lookup] is that lookup,
 * once made; the row's `mainConversationId` is read again from what the lookup kept.
 */
internal fun nextAgentTap(row: RosterRow, unresolved: Set<String>, lookup: MainConversations? = null, canLookUp: Boolean = true): AgentTap {
    if (lookup != null) {
        val found = lookup.main[row.agentId]?.id ?: row.mainConversationId
        return when {
            found != null -> AgentTap.Open(found)
            row.agentId in lookup.unresolved -> AgentTap.SayNotLookedUp
            else -> AgentTap.StartNew
        }
    }
    ConversationSelectionRules.afterAgentTapped(row, null)?.let { return AgentTap.Open(it.conversationId) }
    return when {
        row.agentId !in unresolved -> AgentTap.StartNew
        canLookUp -> AgentTap.LookUpAgain
        else -> AgentTap.SayNotLookedUp
    }
}

/**
 * Whether the result of a lookup still applies (`INV-2760`): [before] is where the person was
 * when the lookup began, [now] where they are when it ended. The person going anywhere else
 * meanwhile — another row, another tab — is a later choice, and it stands: the lookup opens
 * nothing over it.
 */
internal fun lookupStillApplies(before: List<Any?>, now: List<Any?>): Boolean = before == now
