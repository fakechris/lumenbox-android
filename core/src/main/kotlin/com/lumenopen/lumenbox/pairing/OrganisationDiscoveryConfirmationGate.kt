package com.lumenopen.lumenbox.pairing

class OrganisationDiscoveryConfirmationGate {
    private var pendingServerUrl: String? = null

    fun offer(serverUrl: String) {
        pendingServerUrl = serverUrl
    }

    fun continueToSignIn(serverUrl: String): String? {
        if (pendingServerUrl != serverUrl) return null
        pendingServerUrl = null
        return serverUrl
    }

    fun cancel(serverUrl: String) {
        if (pendingServerUrl == serverUrl) pendingServerUrl = null
    }
}
