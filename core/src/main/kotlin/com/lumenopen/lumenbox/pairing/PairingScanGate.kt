package com.lumenopen.lumenbox.pairing

class PairingScanGate {
    private var consumed = false
    private var failedUri: String? = null

    fun accept(uri: String, fromCamera: Boolean): Boolean {
        if (consumed || (fromCamera && uri == failedUri)) return false
        consumed = true
        return true
    }

    fun release(failedOffer: String? = null) {
        consumed = false
        failedUri = failedOffer
    }

    fun onNoQrFound() {
        failedUri = null
    }
}
