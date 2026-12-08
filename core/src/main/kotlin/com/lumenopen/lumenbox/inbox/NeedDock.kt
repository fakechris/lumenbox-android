package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.contract.InboxDecisionItem

/**
 * The need dock of a conversation (INV-2761): what waits on the person in the conversation they
 * are standing in.
 *
 * An item belongs to this conversation when it names it. An item that names no conversation at
 * all belongs to the dock of the agent it is with — but only when that agent is the one being
 * looked at. An item of another conversation stays out of this dock even when the same agent is
 * behind it: it waits somewhere else, and belongs to the `Needs you` list.
 *
 * The order is [NeedsYouOrdering]'s, the same one the `Needs you` list and the first-screen box
 * use, so the item the dock shows first is the item the list shows first.
 */
object NeedDock {
    /** The items waiting in this conversation, in order. */
    fun entries(
        conversationId: String,
        agentId: String?,
        items: List<InboxDecisionItem>,
    ): List<InboxDecisionItem> {
        val here = items.filter { standsIn(it, conversationId, agentId) }
        return NeedsYouOrdering.sorted(here)
    }

    /**
     * The item the dock shows its card for (`INV-2760`): the one a row of the needs-you box asked
     * for by name, while it still stands in this conversation; otherwise the one that waits
     * tightest — the card the dock shows when the conversation was opened without asking for one.
     */
    fun cardOf(
        conversationId: String,
        agentId: String?,
        items: List<InboxDecisionItem>,
        askedForItemId: String? = null,
    ): InboxDecisionItem? {
        val ranked = entries(conversationId, agentId, items)
        return ranked.firstOrNull { it.id == askedForItemId } ?: ranked.firstOrNull()
    }

    /** The item that waits tightest in this conversation, or nothing when nothing waits. */
    fun tightest(
        conversationId: String,
        agentId: String?,
        items: List<InboxDecisionItem>,
    ): InboxDecisionItem? = entries(conversationId, agentId, items).firstOrNull()

    private fun standsIn(
        item: InboxDecisionItem,
        conversationId: String,
        agentId: String?,
    ): Boolean {
        if (item.conversationId == conversationId) return true
        return item.conversationId.isNullOrBlank() && agentId != null && item.agentId == agentId
    }
}

/**
 * How tall the need dock is, and what the rest of the screen keeps (INV-2761).
 *
 * The rules, in the order they are applied:
 *
 * - The keyboard has the room it needs first. With it up the dock is one line and the top bar is
 *   put away; the card that was open is put away with it, but the person's intent is kept, so it
 *   comes back when the keyboard goes down.
 * - Except when the keyboard is up for the open card's own answer field ([typingInDock]): a card
 *   that is put away takes the text being typed with it, so the card stays, the top bar is still
 *   put away, and the composer keeps one line.
 * - With no keyboard and nothing waiting, there is no dock, and the top bar is shown.
 * - With no keyboard and something waiting, the dock is folded, or open when the person opened
 *   it; the composer keeps one line only while the dock is open.
 *
 * Scrolling the stream changes nothing here: the dock is pinned above the composer and neither
 * moves nor resizes with the messages. [scrolling] is a parameter so that this rule has a test
 * watching it, not because it does anything.
 */
object NeedDockLayout {
    /** How tall the dock stands. */
    enum class Height {
        /** Nothing waits: no dock. */
        NONE,

        /** One line: the keyboard is up, or the person wants it small. */
        LINE,

        /** Folded: the item and what can be done with it, on two lines. */
        FOLDED,

        /** Open: the whole card, inside a share of the height on show. */
        OPEN,
    }

    /** What the screen gives the dock, and what it keeps for the rest. */
    data class Layout(
        val dock: Height,
        val topBarShown: Boolean,
        val composerOneLine: Boolean,
    )

    /** A one-line dock is never taller than this. */
    const val LINE_AT_MOST_DP = 44

    /** A folded dock is never taller than this. */
    const val FOLDED_AT_MOST_DP = 72

    /** An opened dock takes at most this share of the height it is given. */
    const val OPEN_SHARE = 0.45

    /**
     * What the screen shows, given what waits, whether the person opened the card, and whether
     * the keyboard is up.
     *
     * [typingInDock] says the keyboard is up for the open card's own answer field rather than for
     * the composer.
     */
    fun resolve(
        waiting: Int,
        opened: Boolean,
        keyboardUp: Boolean,
        scrolling: Boolean = false,
        typingInDock: Boolean = false,
    ): Layout = when {
        keyboardUp && typingInDock && opened && waiting > 0 -> Layout(
            dock = Height.OPEN,
            topBarShown = false,
            composerOneLine = true,
        )

        keyboardUp -> Layout(
            dock = if (waiting > 0) Height.LINE else Height.NONE,
            topBarShown = false,
            composerOneLine = false,
        )

        waiting <= 0 -> Layout(
            dock = Height.NONE,
            topBarShown = true,
            composerOneLine = false,
        )

        opened -> Layout(
            dock = Height.OPEN,
            topBarShown = true,
            composerOneLine = true,
        )

        else -> Layout(
            dock = Height.FOLDED,
            topBarShown = true,
            composerOneLine = false,
        )
    }

    /** The height an opened dock may take of the height it is given. */
    fun openAtMost(visibleHeightDp: Int): Int = (visibleHeightDp * OPEN_SHARE).toInt()
}
