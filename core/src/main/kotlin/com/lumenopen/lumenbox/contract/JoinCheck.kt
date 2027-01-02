package com.lumenopen.lumenbox.contract

import kotlinx.serialization.Serializable

/**
 * What `asked_to_join` gives a phone to wait with (1.37, past the vendored package). Absent from a server
 * of before: the person then signs in again by hand.
 */
@Serializable
data class JoinWaitOffer(val token: String, val checkAgainInSeconds: Int)

/** The part of `DeviceSignIn` the vendored package does not know. */
@Serializable
internal data class DeviceSignInWait(val wait: JoinWaitOffer? = null)

/** `POST /auth/join/check`, answered like a sign-in. */
@Serializable
data class JoinCheckRequest(
    val waitToken: String,
    val deviceName: String,
    val platform: String,
    val stepUpKeyId: String? = null,
    val stepUpPublicKey: String? = null,
)
