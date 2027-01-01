package com.lumenopen.lumenbox.contract

import kotlinx.serialization.Serializable

/**
 * `PairingCodeDescription` in the contract (1.36, one revision past the vendored package): what a scanned
 * code is, before anything is spent. An organisation's server answers it at `POST /auth/pair/describe`; a
 * personal Mac answers the same fields inside the pairing channel (`docs/110 §3.2.1`).
 *
 * Only a code that works (`ready`) names anything. One that is over carries its status alone.
 */
@Serializable
data class PairingCodeDescription(
    val status: String,
    val installation: Installation? = null,
    /** Whose account the code signs in to. */
    val account: Account? = null,
    /**
     * Whole seconds the code still works, as the server counted them when it answered. This is what a
     * phone counts down: its own clock may be wrong.
     */
    val expiresInSeconds: Int? = null,
) {
    @Serializable
    data class Installation(val name: String? = null)

    @Serializable
    data class Account(val name: String? = null)
}

/** `POST /auth/pair/describe`. */
@Serializable
data class PairingCodeDescriptionRequest(val code: String)
