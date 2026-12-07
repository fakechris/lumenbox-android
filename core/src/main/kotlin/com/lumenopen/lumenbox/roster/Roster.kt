package com.lumenopen.lumenbox.roster

import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import com.lumenopen.lumenbox.inbox.parseInstantOrNull
import java.time.Instant

/**
 * The roster of the agents (`INV-2760`): one row for each agent of the installation, in the order
 * the person should look at them, each saying the one thing that can be said about it now.
 *
 * A row is read from what is already on this phone — the agents, their conversations, what waits
 * on the person and what is under way — so the roster is the same on every screen that shows it
 * and can be read without a screen.
 */

/** What the dot beside an agent says; the order of the names is the order of the roster. */
enum class AgentAttention {
    /** Something of this agent waits on the person. */
    WAITING_FOR_YOU,

    /** It is working: the server says so, something it does is under way, or its conversation is. */
    WORKING,

    /** One of its conversations changed since the person last opened it. */
    HAS_NEWS,

    /** Nothing of the above. */
    IDLE,
}

/** One agent as the roster shows it. */
data class RosterRow(
    val agentId: String,
    val name: String,
    /** Its role in a few words (`Agent.title`). */
    val title: String?,
    val teams: List<String>,
    /** It has a desktop this phone can watch. */
    val hasDesktop: Boolean,
    val attention: AgentAttention,
    /** How many things wait on the person from this agent. */
    val waiting: Int,
    /** How many things it is doing, when that was read; null when it was not. */
    val doing: Int?,
    /** When its main conversation last changed, as the server wrote it. */
    val updatedAt: String?,
    /** Its main conversation, when it has one: the one a tap opens. */
    val mainConversationId: String?,
)

/** What the roster is read from. */
data class RosterInput(
    val agents: List<AgentDesktopSummary>,
    val conversations: List<ConversationSummary> = emptyList(),
    val inbox: List<InboxDecisionItem> = emptyList(),
    /** How many things each agent is doing, for the agents it was read for. */
    val doing: Map<String, Int> = emptyMap(),
    /** For each conversation the person opened: its `updatedAt` as it was when they did. */
    val lastOpened: Map<String, String> = emptyMap(),
)

object Roster {
    /** The conversation an agent is opened by: its `main` one, the one that changed last. */
    fun mainConversationOf(conversations: List<ConversationSummary>, agentId: String): ConversationSummary? =
        conversations.filter { it.agentId == agentId && it.kind == "main" }.maxByOrNull { parseInstantOrNull(it.updatedAt) ?: Instant.MIN }

    /**
     * The rows, the ones to look at first first: what waits on the person, then what is working,
     * then what changed, then the rest. Within one of these the conversation that changed last
     * comes first; two that changed at the same time keep the order the agents came in, so the
     * roster does not jump under the thumb.
     */
    fun rows(input: RosterInput): List<RosterRow> {
        val waitingByAgent = HashMap<String, Int>()
        for (item in input.inbox) {
            item.agentId?.let { waitingByAgent[it] = (waitingByAgent[it] ?: 0) + 1 }
        }
        val runningByAgent = input.conversations.filter { it.running }.map { it.agentId }.toSet()
        return input.agents.map { agent ->
            val main = mainConversationOf(input.conversations, agent.id)
            val itsConversations = input.conversations.filter { it.agentId == agent.id }
            val waiting = waitingByAgent[agent.id] ?: 0
            val doing = input.doing[agent.id]
            val working = agent.status == "working" || (doing ?: 0) > 0 || agent.id in runningByAgent
            val news = itsConversations.any { hasNews(it.updatedAt, input.lastOpened[it.id]) }
            RosterRow(
                agentId = agent.id,
                name = agent.name,
                title = agent.title,
                teams = agent.teams,
                hasDesktop = agent.hasDesktop,
                attention = when {
                    waiting > 0 -> AgentAttention.WAITING_FOR_YOU
                    working -> AgentAttention.WORKING
                    news -> AgentAttention.HAS_NEWS
                    else -> AgentAttention.IDLE
                },
                waiting = waiting,
                doing = doing,
                updatedAt = main?.updatedAt,
                mainConversationId = main?.id,
            )
        }.sortedWith(
            compareBy<RosterRow> { it.attention }
                .thenByDescending { parseInstantOrNull(it.updatedAt) ?: Instant.MIN },
        )
    }

    /**
     * Whether a conversation changed since the person last opened it. A conversation never
     * opened, or a time that cannot be read, is not news: nothing says otherwise.
     */
    fun hasNews(updatedAt: String?, lastOpenedAt: String?): Boolean {
        val changed = parseInstantOrNull(updatedAt) ?: return false
        val opened = parseInstantOrNull(lastOpenedAt) ?: return false
        return changed.isAfter(opened)
    }

    /** The teams of these rows, each once, in order: what the roster's filter offers. */
    fun teams(rows: List<RosterRow>): List<String> = rows.flatMap { it.teams }.filter { it.isNotBlank() }.distinct().sorted()
}
