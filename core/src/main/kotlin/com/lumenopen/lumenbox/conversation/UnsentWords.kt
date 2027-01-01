package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.storage.InstallationStore

/**
 * What the person wrote that only this phone holds: what leaving an account loses, counted for the
 * question asked first (`INV-2697`). Messages waiting to go or refused (a share to a conversation is
 * one), conversations not yet started, and answers given while offline; what is still being typed is
 * the composer's to count.
 */
object UnsentWords {
    /** Zero for a store that no longer opens: leaving is then the way out, and is not held up. */
    fun count(store: InstallationStore, connectionId: String): Int = runCatching {
        val offline = store.openOfflineStore(connectionId)
        offline.rowKeys(ConversationAndBoardCoordinator.STAGED_BUNDLES_TABLE).size +
            offline.rowKeys(LightManagementCoordinator.PENDING_CREATE_CONV_TABLE).size +
            offline.pendingOutboundCount()
    }.getOrDefault(0)
}
