package com.lumenopen.lumenbox.roster

/**
 * Where a row of the needs-you box opens (`INV-2760`). A thing that waits inside a conversation
 * opens that conversation with its card up on the dock (`INV-2761`); a thing that belongs to no
 * conversation — an organisation's knowledge confirmation, say — opens on 事 › 需要你 with its
 * card lit.
 */
sealed interface BoxRowOpen {
    /** The installation the thing waits on: the shell switches to it first when it is not the one shown. */
    val installationId: String

    /** The inbox item, so its card is the one raised or lit. */
    val inboxId: String

    data class InConversation(
        override val installationId: String,
        override val inboxId: String,
        val conversationId: String,
    ) : BoxRowOpen

    data class OnNeedsYou(
        override val installationId: String,
        override val inboxId: String,
    ) : BoxRowOpen

    companion object {
        fun of(entry: NeedsYouEntry): BoxRowOpen {
            val conversationId = entry.item.conversationId?.takeIf { it.isNotBlank() }
            return if (conversationId != null) {
                InConversation(entry.installationId, entry.item.id, conversationId)
            } else {
                OnNeedsYou(entry.installationId, entry.item.id)
            }
        }
    }
}
