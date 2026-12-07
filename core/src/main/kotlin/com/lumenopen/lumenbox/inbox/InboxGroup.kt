package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.contract.InboxDecisionItem

/**
 * The five groups 「需要你」 is shown in (`INV-2762`), as the Mac names and orders them
 * (`ui.next.group.*`): 等你回答 / 等你批准 / 待验收 / 卡住了 / 其他需要处理的. The words
 * themselves are the app's, from its resources.
 */
enum class InboxGroup {
    ANSWER,
    APPROVE,
    REVIEW,
    STUCK,
    OTHER,
}

/**
 * What an inbox item is, as the contract's `InboxItem.kind` names it: the sixteen kinds the phone
 * presents (`INV-2762`). A kind that is not here yet is still shown, by its own title and detail.
 */
enum class InboxKind(val wireName: String) {
    APPROVAL("approval"),
    OUTBOX("outbox"),
    QUESTION("question"),
    SECRET("secret"),
    CLOSE_PROPOSAL("close-proposal"),
    REVIEW("review"),
    NUDGED("nudged"),
    REAUTHORIZE("reauthorize"),
    FLAGGED("flagged"),
    PAUSED("paused"),
    ROUTINE_PAUSED("routine-paused"),
    EXCEPTION("exception"),
    UNDELIVERABLE("undeliverable"),
    UNANSWERED("unanswered"),
    VERIFICATION("verification"),
    ORG_KNOWLEDGE("org-knowledge");

    companion object {
        fun of(wireKind: String): InboxKind? = entries.firstOrNull { it.wireName == wireKind }
    }
}

/** One group of what waits, in the order the list shows it. */
data class InboxGrouped(val group: InboxGroup, val items: List<InboxDecisionItem>)

/**
 * Which group a thing waits in (`INV-2762`), as the Mac groups them (`nextInboxGroupOf`): a thing
 * that only asks to be read — `decision: false` — is something to know whatever its kind, and sits
 * under 其他需要处理的, read-only.
 */
object InboxGrouping {
    private val groupOfKind: Map<String, InboxGroup> = buildMap {
        for (kind in listOf("question", "unanswered")) put(kind, InboxGroup.ANSWER)
        for (kind in listOf("approval", "outbox", "close-proposal", "reauthorize")) put(kind, InboxGroup.APPROVE)
        put("review", InboxGroup.REVIEW)
        for (kind in listOf("paused", "undeliverable", "exception", "spend-limit", "provider-resting", "routine-paused", "boundary-probe")) {
            put(kind, InboxGroup.STUCK)
        }
    }

    fun groupOf(item: InboxDecisionItem): InboxGroup =
        if (!item.isDecision) InboxGroup.OTHER else groupOfKind[item.wire.kind] ?: InboxGroup.OTHER

    /**
     * What waits, group by group in the Mac's order, each group in the one order the box and the
     * list share ([NeedsYouOrdering]). A group with nothing in it is left out.
     */
    fun grouped(items: List<InboxDecisionItem>): List<InboxGrouped> =
        InboxGroup.entries.mapNotNull { group ->
            val inGroup = NeedsYouOrdering.sorted(items.filter { groupOf(it) == group })
            if (inGroup.isEmpty()) null else InboxGrouped(group, inGroup)
        }
}
