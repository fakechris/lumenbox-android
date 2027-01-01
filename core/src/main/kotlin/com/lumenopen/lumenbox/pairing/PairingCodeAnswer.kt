package com.lumenopen.lumenbox.pairing

import com.lumenopen.lumenbox.contract.PairingCodeDescription

/**
 * What an organisation's server or a personal Mac said a scanned code is. Every check behind it is the
 * server's; the phone only shows the answer.
 */
sealed interface PairingCodeAnswer {
    /** The code works. Each part is null where the answer did not say it. */
    data class Works(val installation: String?, val account: String?, val seconds: Int?) : PairingCodeAnswer

    data object Expired : PairingCodeAnswer
    data object Used : PairingCodeAnswer

    /** Never one of this server's codes, or one it no longer knows. */
    data object Unknown : PairingCodeAnswer

    companion object {
        /** A server or a Mac from before codes were described: it pairs as it always did. */
        val NOT_SAID = Works(installation = null, account = null, seconds = null)

        fun of(description: PairingCodeDescription): PairingCodeAnswer = when (description.status) {
            "ready" -> Works(
                installation = description.installation?.name?.takeIf { it.isNotBlank() },
                account = description.account?.name?.takeIf { it.isNotBlank() },
                seconds = description.expiresInSeconds,
            )
            "expired" -> Expired
            "used" -> Used
            // A status this app was not built with is a code that does not work.
            else -> Unknown
        }
    }
}
