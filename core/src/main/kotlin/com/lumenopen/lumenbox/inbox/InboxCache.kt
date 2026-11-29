package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.storage.ConnectionOfflineStore
import kotlinx.serialization.builtins.ListSerializer

/**
 * The person's inbox as the app keeps it between launches: the items as the server sent them
 * (`InboxItem`), not the app's own views of them, so an app that learns a kind later maps what it
 * already has instead of starting over.
 */
object InboxCache {
    const val TABLE = "inboxSnapshot"
    private const val ITEMS_ROW = "items"

    fun read(offline: ConnectionOfflineStore): List<InboxItem> =
        offline.getJson(TABLE, ITEMS_ROW, ListSerializer(InboxItem.serializer())) ?: emptyList()

    fun write(offline: ConnectionOfflineStore, items: List<InboxItem>) {
        offline.putJson(TABLE, ITEMS_ROW, ListSerializer(InboxItem.serializer()), items)
    }

    fun remove(offline: ConnectionOfflineStore, itemId: String): List<InboxItem> {
        val remaining = read(offline).filterNot { it.id == itemId }
        write(offline, remaining)
        return remaining
    }

    /** The items as the app shows them. */
    fun views(offline: ConnectionOfflineStore): List<InboxDecisionItem> = read(offline).map { InboxDecisionItem.from(it) }
}
