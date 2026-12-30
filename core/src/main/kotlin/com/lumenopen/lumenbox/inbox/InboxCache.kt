package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.storage.ConnectionOfflineStore
import kotlinx.serialization.builtins.ListSerializer
import java.util.concurrent.ConcurrentHashMap

/**
 * The person's inbox as the app keeps it between launches: the items as the server sent them
 * (`InboxItem`), not the app's own views of them, so an app that learns a kind later maps what it
 * already has instead of starting over.
 *
 * What goes in is ordered, per connection, against what is taken out (`INV-2584`). A card the
 * server says is gone is taken out ([remove]); a listing of the inbox that was asked for before
 * that and answered after it holds the card still, and published as it came would put it back —
 * as something to submit again, and be refused again. So a listing goes in through [reading],
 * which drops what was taken out while it was out. It is one process's order: the reads and the
 * removals it orders do not outlive it.
 */
object InboxCache {
    internal suspend fun allPages(first: InboxPage, next: suspend (String) -> InboxPage): List<InboxItem> {
        val items = first.items.toMutableList()
        val seen = mutableSetOf<String>()
        var cursor = first.nextCursor
        while (cursor != null) {
            if (!seen.add(cursor) || cursor.isBlank()) throw java.io.IOException()
            val page = next(cursor)
            items += page.items
            cursor = page.nextCursor
        }
        return items.distinctBy { it.id }
    }

    const val TABLE = "inboxSnapshot"
    private const val ITEMS_ROW = "items"

    /** One connection's cards taken out while reads of its inbox were out, and how many of those are out. */
    private class TakenOut {
        val cardIds = ArrayList<String>()
        var readsOut = 0
    }

    private val takenOut = ConcurrentHashMap<String, TakenOut>()

    private fun takenOutOf(connectionId: String): TakenOut = takenOut.getOrPut(connectionId) { TakenOut() }

    fun read(offline: ConnectionOfflineStore): List<InboxItem> =
        offline.getJson(TABLE, ITEMS_ROW, ListSerializer(InboxItem.serializer())).orEmpty()
            .filterNot { it.kind == "approval" && offline.approvalResult(it.id) != null }

    /** Puts [items] in as they are. A listing of the inbox goes in through [reading], not here. */
    fun write(offline: ConnectionOfflineStore, items: List<InboxItem>) {
        val kept = items.filterNot { it.kind == "approval" && offline.approvalResult(it.id) != null }
        offline.putJson(TABLE, ITEMS_ROW, ListSerializer(InboxItem.serializer()), kept)
    }

    /**
     * A listing of [connectionId]'s inbox on its way into the cache. [read] asks the server; this
     * is out from before its first request goes until it has answered. What it answers is what
     * goes in through [cache] — less any card taken out while this was out. A card taken out
     * before this set out is not dropped: the server had already stopped having it then, and what
     * it answers now says whether it asks again.
     *
     * Null when [read] answers null, and nothing goes in. A [read] that throws is back too, with
     * nothing, and the failure comes back as it was.
     *
     * [cache] is called with what is kept and how many cards were dropped, under the same order as
     * [remove], so nothing is taken out between what is dropped here and what goes in. What a
     * caller keeps beside the list — a tag naming the server's answer — is not good for a list a
     * card was dropped from.
     */
    suspend fun reading(
        connectionId: String,
        offline: ConnectionOfflineStore? = null,
        cache: (kept: List<InboxItem>, dropped: Int) -> Unit,
        read: suspend () -> List<InboxItem>?,
    ): List<InboxItem>? {
        val takenOut = takenOutOf(connectionId)
        val setOutAt = synchronized(takenOut) {
            takenOut.readsOut += 1
            takenOut.cardIds.size
        }
        try {
            val answered = read() ?: return null
            return synchronized(takenOut) {
                val gone = if (setOutAt == 0) takenOut.cardIds.toSet() else takenOut.cardIds.subList(setOutAt, takenOut.cardIds.size).toSet()
                val kept = answered.filterNot {
                    it.id in gone || (it.kind == "approval" && offline?.approvalResult(it.id) != null)
                }
                cache(kept, answered.size - kept.size)
                kept
            }
        } finally {
            synchronized(takenOut) {
                takenOut.readsOut -= 1
                // With no read out, nothing taken out is owed to a read that sets out later.
                if (takenOut.readsOut == 0) takenOut.cardIds.clear()
            }
        }
    }

    /** [reading] for [offline]'s connection, putting what is kept into [offline]. */
    suspend fun reading(offline: ConnectionOfflineStore, read: suspend () -> List<InboxItem>?): List<InboxItem>? =
        reading(offline.connectionId, offline, cache = { kept, _ -> write(offline, kept) }, read = read)

    /**
     * Takes a card out, and has it kept out of every listing of this connection's inbox that was
     * out when it was taken. What remains is returned, and is what the cache holds — unless the
     * cache cannot be written, when that failure comes back.
     */
    fun remove(offline: ConnectionOfflineStore, itemId: String): List<InboxItem> =
        removeAll(offline, setOf(itemId))

    internal fun removeAll(offline: ConnectionOfflineStore, ids: Set<String>): List<InboxItem> {
        val takenOut = takenOutOf(offline.connectionId)
        return synchronized(takenOut) {
            takenOut.cardIds += ids
            val remaining = read(offline).filterNot { it.id in ids }
            write(offline, remaining)
            remaining
        }
    }

    /** The items as the app shows them. */
    fun views(offline: ConnectionOfflineStore): List<InboxDecisionItem> = read(offline).map { InboxDecisionItem.from(it) }
}
