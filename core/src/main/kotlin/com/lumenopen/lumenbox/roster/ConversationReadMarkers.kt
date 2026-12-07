package com.lumenopen.lumenbox.roster

import com.lumenopen.lumenbox.storage.ConnectionOfflineStore
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * When the person last opened each conversation of an installation (`INV-2760`), kept in that
 * installation's encrypted store.
 *
 * It is this phone's own record — another phone does not have it — and it is what «something new»
 * is read against ([Roster.hasNews]) until the contract says what the person has not seen.
 * A record that cannot be read is no record: the roster then says nothing is new rather than fail.
 */
class ConversationReadMarkers(private val offline: () -> ConnectionOfflineStore) {
    /** For each conversation the person opened: its `updatedAt` as it was when they did. */
    fun lastOpened(): Map<String, String> =
        runCatching { offline().getJson(TABLE, ROW, MARKS) }.getOrNull() ?: emptyMap()

    /** The person opened a conversation: remember it as it is now, so what changes after is news. */
    fun opened(conversationId: String, updatedAt: String?) {
        if (updatedAt.isNullOrBlank()) return
        val marks = lastOpened().toMutableMap()
        marks[conversationId] = updatedAt
        offline().putJson(TABLE, ROW, MARKS, marks)
    }

    private companion object {
        val MARKS = MapSerializer(String.serializer(), String.serializer())
        const val TABLE = "conversationReadMarkers"
        const val ROW = "lastOpened"
    }
}
