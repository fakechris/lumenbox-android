package com.lumenopen.lumenbox.app.share

import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import com.lumenopen.lumenbox.share.ShareTarget
import java.time.Instant

/** Which of the two kinds of place a share goes to. */
internal enum class ShareKind { AGENT, CONVERSATION }

/** One place a share can go, as the sheet lists it. */
internal sealed interface ShareChoice {
    val id: String
    val name: String

    /**
     * Whether the share goes to an agent's main conversation of an organisation, where the other
     * members with access to that agent may read it (`INV-2901`). The sheet says so before the send.
     */
    val seenByOtherMembers: Boolean

    val kind: ShareKind get() = when (this) {
        is Agent -> ShareKind.AGENT
        is Conversation -> ShareKind.CONVERSATION
    }

    data class Agent(override val id: String, override val name: String, override val seenByOtherMembers: Boolean = false) : ShareChoice

    data class Conversation(override val id: String, override val name: String, override val seenByOtherMembers: Boolean = false) : ShareChoice
}

internal fun ShareChoice.target(): ShareTarget = when (this) {
    is ShareChoice.Agent -> ShareTarget.Agent(id, name)
    is ShareChoice.Conversation -> ShareTarget.Conversation(id)
}

/** The one text that goes with a share: what was shared, then what the person added under it. */
internal fun shareMessageText(shared: String, note: String): String =
    listOf(shared.trim(), note.trim()).filter { it.isNotEmpty() }.joinToString("\n\n")

/** What the person has chosen in the sheet so far. */
internal data class ShareIntakeForm(
    val kind: ShareKind = ShareKind.AGENT,
    val chosen: ShareChoice? = null,
    val note: String = "",
) {
    fun choose(choice: ShareChoice): ShareIntakeForm = copy(kind = choice.kind, chosen = choice)

    /** A quick action's words replace whatever note was typed. */
    fun quickNote(words: String): ShareIntakeForm = copy(note = words)

    /**
     * Another kind of place to look at. What was chosen under the other kind is not a choice
     * here: the list would show nothing picked, and the send would still have a place.
     */
    fun ofKind(kind: ShareKind): ShareIntakeForm =
        if (chosen?.kind == kind) copy(kind = kind) else copy(kind = kind, chosen = null)

    val target: ShareTarget? get() = chosen?.target()

    fun message(shared: String): String = shareMessageText(shared, note)

    fun canSend(nothingToShare: Boolean): Boolean = chosen != null && !nothingToShare
}

/** Who and where a share can go: what this phone has of the installation, read off its cache. */
internal data class ShareTargets(
    val agents: List<ShareChoice.Agent>,
    val conversations: List<ShareChoice.Conversation>,
) {
    fun of(kind: ShareKind): List<ShareChoice> = when (kind) {
        ShareKind.AGENT -> agents
        ShareKind.CONVERSATION -> conversations
    }

    val isEmpty: Boolean get() = agents.isEmpty() && conversations.isEmpty()

    companion object {
        /**
         * [startsInMainConversation]: a conversation opened here for an agent is that agent's main
         * one, as the installation does it. [isOrganisation]: of an organisation, where others have
         * access to an agent; on a personal Mac there is nobody else.
         */
        fun of(
            agents: List<AgentDesktopSummary>,
            conversations: List<ConversationSummary>,
            startsInMainConversation: Boolean = false,
            isOrganisation: Boolean = false,
        ): ShareTargets {
            // Only conversations this credential may write in.
            val writable = conversations.filter { it.canWrite }
            // Where a share goes for an agent: the `main` conversation of that agent this phone may
            // write in, when it knows of one — as the sender picks it — and a new one otherwise.
            val main = writable.filter { it.kind == "main" }
            return ShareTargets(
                agents = agents.map { agent ->
                    ShareChoice.Agent(
                        id = agent.id,
                        name = agent.name,
                        seenByOtherMembers = isOrganisation && (main.any { it.agentId == agent.id } || startsInMainConversation),
                    )
                },
                // The one that changed last first, by when it changed; the undated ones last.
                conversations = writable
                    .sortedByDescending { runCatching { Instant.parse(it.updatedAt.orEmpty()) }.getOrDefault(Instant.MIN) }
                    .map {
                        ShareChoice.Conversation(id = it.id, name = it.title.ifBlank { it.agentName ?: it.id }, seenByOtherMembers = isOrganisation && it.kind == "main")
                    },
            )
        }
    }
}
