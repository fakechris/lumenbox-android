package com.lumenopen.lumenbox.roster

import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException

/**
 * What a read of another installation's inbox says about that installation (`INV-2760`). The box
 * over every installation counts each installation's inbox from its own read; when a read fails,
 * whether the installation can be reached at all right now is the one thing worth keeping.
 */
object OthersInboxRead {
    /**
     * Whether an installation whose inbox read ended in [error] counts as unreachable now. An
     * error envelope is the installation's own answer — access removed, a sign-in that ran out, a
     * refusal — so it is reachable, only not usable, and its cached count stands. Anything else
     * (a timeout, a connection that did not open) is this phone not getting through: what is
     * cached may be long old, so it is not counted, and the box names the installation instead.
     */
    fun unreachableAfter(error: Throwable): Boolean = error !is ApiEnvelopeException && error !is OrganisationAuthException
}
