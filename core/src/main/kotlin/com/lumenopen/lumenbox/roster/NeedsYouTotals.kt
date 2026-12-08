package com.lumenopen.lumenbox.roster

import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.inbox.NeedsYouOrdering

/** What one installation has waiting on the person (`INV-2760`). */
data class InstallationNeedsYou(
    val installationId: String,
    val installationName: String,
    /** Whether this phone can reach the installation now; when it cannot, its share is not counted. */
    val reachable: Boolean,
    val items: List<InboxDecisionItem>,
)

/** One thing that waits on the person, and the installation it came from. */
data class NeedsYouEntry(val installationId: String, val installationName: String, val item: InboxDecisionItem)

/**
 * What waits on the person over every installation (`INV-2760`): the box on the first screen and
 * the badge count this. It is worked out on this phone — each installation's inbox read once and
 * put together — and two things are left out on purpose: an installation this phone cannot reach
 * is not counted (it is named under the box instead), and work and automations are not added up
 * over installations.
 */
data class NeedsYouTotals private constructor(val entries: List<NeedsYouEntry>, val unreachable: List<String>) {
    /** How many things wait on the person, over the installations that can be reached. */
    val count: Int get() = entries.size

    /** The ones that wait tightest, as many as the box shows. */
    val tightest: List<NeedsYouEntry> get() = entries.take(BOX_SIZE)

    /** How many are left beyond what the box shows. */
    val more: Int get() = (entries.size - BOX_SIZE).coerceAtLeast(0)

    companion object {
        /** How many the box shows before it says how many more there are. */
        const val BOX_SIZE = 3

        /**
         * The entries in the order the tab shows them too ([NeedsYouOrdering]); the sort is
         * stable, so between two that rank the same the installation that comes first still does.
         */
        fun of(installations: List<InstallationNeedsYou>): NeedsYouTotals {
            val entries = installations
                .filter { it.reachable }
                .flatMap { installation -> installation.items.map { NeedsYouEntry(installation.installationId, installation.installationName, it) } }
            val unreachable = installations.filterNot { it.reachable }.map { it.installationName }
            return NeedsYouTotals(NeedsYouOrdering.sortedBy(entries) { it.item }, unreachable)
        }

        /** The same reading for one installation: what its own tab and badge count. */
        fun ofOne(installationId: String, installationName: String, items: List<InboxDecisionItem>): NeedsYouTotals =
            of(listOf(InstallationNeedsYou(installationId, installationName, reachable = true, items = items)))
    }
}
