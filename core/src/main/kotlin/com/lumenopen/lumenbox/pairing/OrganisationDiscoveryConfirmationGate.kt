package com.lumenopen.lumenbox.pairing

/** Holds the scanned organisation QR ([QrScanOutcome.Organisation.scanKey]) until the person confirms it, once. */
class OrganisationDiscoveryConfirmationGate {
    private var pendingKey: String? = null

    fun offer(scanKey: String) {
        pendingKey = scanKey
    }

    fun continueToSignIn(scanKey: String): String? {
        if (pendingKey != scanKey) return null
        pendingKey = null
        return scanKey
    }

    fun cancel(scanKey: String) {
        if (pendingKey == scanKey) pendingKey = null
    }
}
