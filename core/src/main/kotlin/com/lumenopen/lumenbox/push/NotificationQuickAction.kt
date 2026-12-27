package com.lumenopen.lumenbox.push

import com.lumenopen.lumenbox.contract.ApprovalGrantScope
import com.lumenopen.lumenbox.contract.InboxDecisionItem

/**
 * What a notification offers to do where the person sees it, instead of in the app (`INV-2276`):
 * an approval allowed once or explicitly denied,
 * and putting the notice off until later. No other card has one: what needs a proof, or words,
 * is answered in the app, where the phone's credential can be asked.
 */
data class NotificationQuickAction(
    /** The installation the card is on. */
    val connectionId: String,
    /** The inbox item the approval is answered for. */
    val itemId: String,
    val canDeny: Boolean = false,
) {
    companion object {
        /**
         * The quick action for a card this phone holds, or null when there is none to offer: no
         * card, a card that needs a proof, or one that is not an approval offering a single allow.
         * The card's own `actions` and `scopes` are asked — the server's word on what may be done.
         */
        fun forCard(connectionId: String, item: InboxDecisionItem?): NotificationQuickAction? {
            val approval = item as? InboxDecisionItem.ToolApproval ?: return null
            if (approval.stepUpRequired) return null
            if (!approval.may("allow") || ApprovalGrantScope.ONCE.wireName !in approval.scopes) return null
            return NotificationQuickAction(connectionId = connectionId, itemId = approval.id, canDeny = approval.may("deny"))
        }
    }
}
