package com.lumenopen.lumenbox.roster

/**
 * Which conversation is open, and how it came to be open (`INV-2760`).
 *
 * A value, not a holder: the screen keeps it, and every change to it goes through
 * [ConversationSelectionRules], so what moves the selection is written once and read without
 * a screen. What does not move it is written there too.
 */
data class ConversationSelection(
    val conversationId: String,
    val agentId: String?,
    /** The thing waiting on the person that was tapped to get here, when one was: its card is scrolled into view. */
    val inboxId: String? = null,
    val origin: Origin,
) {
    /** How the conversation came to be open. */
    enum class Origin { ROSTER, LIST, BOARD, INBOX }
}

/** How the open conversation changes, and when it does not (`INV-2760`). */
object ConversationSelectionRules {
    /** The person opened a conversation — from the roster, from the list, or from a thing waiting on them. */
    fun opened(conversationId: String, agentId: String?, origin: ConversationSelection.Origin, inboxId: String? = null): ConversationSelection =
        ConversationSelection(conversationId, agentId, inboxId, origin)

    /** The person opened one from the board: it is the open one now, wherever they were before. */
    fun openedFromBoard(conversationId: String, agentId: String?): ConversationSelection =
        opened(conversationId, agentId, ConversationSelection.Origin.BOARD)

    /**
     * The list of conversations changed. The open one stays open, unless it is gone from the
     * list: then nothing is open, and the first screen is the roster again.
     */
    fun afterConversationsChanged(selection: ConversationSelection?, conversationIds: Set<String>): ConversationSelection? =
        selection?.takeIf { it.conversationId in conversationIds }

    /**
     * Something changed in a conversation. The open one is not moved: the person is not pulled
     * out of what they are reading because something else changed (INV-2281).
     */
    fun afterSomethingChanged(selection: ConversationSelection?): ConversationSelection? = selection

    /** The person opened an agent from the roster: its main conversation, when it has one; null when it has none yet. */
    fun afterAgentTapped(row: RosterRow, selection: ConversationSelection?): ConversationSelection? =
        row.mainConversationId?.let { opened(it, row.agentId, ConversationSelection.Origin.ROSTER) } ?: selection
}
