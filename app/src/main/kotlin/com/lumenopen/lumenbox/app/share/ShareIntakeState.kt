package com.lumenopen.lumenbox.app.share

import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import com.lumenopen.lumenbox.share.ShareTarget

/** Which of the two kinds of place a share goes to. */
internal enum class ShareKind { AGENT, CONVERSATION }

/** One place a share can go, as the sheet lists it. */
internal sealed interface ShareChoice {
    val id: String
    val name: String
    val kind: ShareKind get() = when (this) {
        is Agent -> ShareKind.AGENT
        is Conversation -> ShareKind.CONVERSATION
    }

    data class Agent(override val id: String, override val name: String) : ShareChoice

    data class Conversation(override val id: String, override val name: String) : ShareChoice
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
        fun of(agents: List<AgentDesktopSummary>, conversations: List<ConversationSummary>): ShareTargets = ShareTargets(
            agents = agents.map { ShareChoice.Agent(id = it.id, name = it.name) },
            // Only conversations this credential may write in, the one that changed last first.
            conversations = conversations
                .filter { it.canWrite }
                .sortedByDescending { it.updatedAt.orEmpty() }
                .map { ShareChoice.Conversation(id = it.id, name = it.title.ifBlank { it.agentName ?: it.id }) },
        )
    }
}
