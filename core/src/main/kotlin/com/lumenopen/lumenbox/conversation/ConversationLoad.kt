package com.lumenopen.lumenbox.conversation

enum class ConversationLoad {
    Loading, Loaded, Failed, Offline, StreamDisconnected;

    fun showsEmpty(itemCount: Int): Boolean = this == Loaded && itemCount == 0
}
