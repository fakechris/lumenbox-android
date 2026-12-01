package com.lumenopen.lumenbox.conversation

enum class ConversationLoad {
    Loading, Loaded, Failed, Offline, StreamDisconnected, Missing;

    fun showsEmpty(itemCount: Int): Boolean = this == Loaded && itemCount == 0
}

class ConversationNotFoundException : IllegalStateException("Conversation no longer exists")
