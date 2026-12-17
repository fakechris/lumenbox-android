package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.contract.InboxDecisionItem

/**
 * What a button of a row does, as the contract names it in an item's `actions`. The buttons of a
 * row are its item's `actions` and nothing else (`INV-2762`): none is chosen by kind, and an item
 * that offers none is read-only.
 */
enum class InboxAction(val wireName: String) {
    /** `POST /approvals/{approval.id}`: allow the tool call. */
    ALLOW("allow"),

    /** The same, refusing it. */
    DENY("deny"),

    /** `POST /inbox/{id}/answer`: words. */
    ANSWER("answer"),

    /** A draft, as it stands. */
    APPROVE("approve"),

    /** A draft, rewritten before it goes. */
    EDIT("edit"),

    /** A draft, refused. */
    REJECT("reject"),

    /** A secret, into the vault. */
    SAVE("save"),

    /** Something only to know, put aside as read. */
    DISMISS("dismiss"),

    /** `POST /work/{workId}/decisions`: count it as done. */
    DONE("done"),

    /** Refuse a proposal to close it. */
    KEEP_OPEN("keep-open"),

    /** Ask again later. */
    PUT_OFF("put-off"),

    /** Stop it and drop it. */
    STOP("stop"),

    READ_REPLY("read-reply");

    companion object {
        fun of(wireName: String): InboxAction? = entries.firstOrNull { it.wireName == wireName }
    }
}

/** The buttons a row offers (`INV-2762`). */
object InboxActions {
    /**
     * What the item offers, in the order it offers it. A notice (`decision: false`) offers nothing:
     * it is read and put aside. An action the phone does not know is not offered as a button.
     */
    fun offered(item: InboxDecisionItem): List<InboxAction> =
        if (!item.isDecision || item.wire.kind == "review") {
            emptyList()
        } else {
            item.actions.mapNotNull(InboxAction::of).distinct()
        }

    /** Whether the row is read-only: nothing to press, so its detail is what it says. */
    fun isReadOnly(item: InboxDecisionItem): Boolean = offered(item).isEmpty()
}

/**
 * Where a row opens (`INV-2762`): a thing that waits in a conversation — or with an agent that has
 * one — opens that conversation with its card up on the dock; a thing that is only about work opens
 * the task's detail; a thing with neither, an organisation's knowledge confirmation say, is answered
 * where it stands.
 */
sealed interface InboxLanding {
    /** The inbox item: the card to raise or light. */
    val inboxId: String

    data class Conversation(override val inboxId: String, val conversationId: String) : InboxLanding

    data class TaskDetail(override val inboxId: String, val workId: String, val readOnly: Boolean = false) : InboxLanding

    data class InPlace(override val inboxId: String) : InboxLanding

    companion object {
        /**
         * [mainConversationOf] names an agent's main conversation, for a thing that is with an agent
         * and in no conversation of its own; `null` when this phone knows of none.
         */
        fun of(
            item: InboxDecisionItem,
            mainConversationOf: (agentId: String) -> String? = { null },
        ): InboxLanding {
            if (item.may(InboxAction.READ_REPLY.wireName)) return InPlace(item.id)
            val ownConversation = item.conversationId?.takeIf { it.isNotBlank() }
            val workId = item.workId?.takeIf { it.isNotBlank() }
            if (item.wire.kind == "review") {
                if (workId != null) return TaskDetail(item.id, workId, readOnly = true)
                if (ownConversation != null) return Conversation(item.id, ownConversation)
                return InPlace(item.id)
            }
            val agentConversation = item.agentId?.takeIf { it.isNotBlank() }?.let(mainConversationOf)?.takeIf { it.isNotBlank() }
            val conversationId = ownConversation ?: agentConversation
            if (conversationId != null) return Conversation(item.id, conversationId)
            return if (workId != null) TaskDetail(item.id, workId) else InPlace(item.id)
        }
    }
}
