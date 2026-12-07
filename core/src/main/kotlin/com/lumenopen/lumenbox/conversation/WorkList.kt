package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.OpenEnum

/** What the task list shows (`INV-2762`): what the person owes on — the default — or everything. */
enum class WorkFilter {
    OWES_ME,
    ALL,
}

/**
 * What the person owes on a piece of work (`Work.waitKind`), as the contract names the kinds. The
 * plain words for each are the app's, from its resources; a kind that is not here yet is still
 * shown, as [OpenEnum.Other].
 */
enum class WaitKind(val wireName: String) {
    QUESTION("question"),
    REVIEW("review"),
    CLOSE_PROPOSAL("close-proposal"),
    REAUTHORIZE("reauthorize"),
    FLAGGED("flagged"),
    NUDGED("nudged"),
    WAITING("waiting");

    companion object {
        /** `null` when nothing is said to be owed — no kind was given. */
        fun of(raw: String?): OpenEnum<WaitKind>? {
            val kind = raw?.takeIf { it.isNotBlank() } ?: return null
            val known = entries.firstOrNull { it.wireName == kind }
            return if (known != null) OpenEnum.Known(known, kind) else OpenEnum.Other(kind)
        }
    }
}

/** An agent the task list can be filtered by. */
data class WorkAgent(val id: String, val name: String)

/** The task list (`事 › 任务`, `INV-2762`), in the server's order. */
object WorkList {
    /** What the filter lets through: what the person owes on, or everything; one agent's, or every agent's. */
    fun rows(
        items: List<WorkItemSummary>,
        filter: WorkFilter = WorkFilter.OWES_ME,
        agentId: String? = null,
    ): List<WorkItemSummary> = items.filter { work ->
        (filter == WorkFilter.ALL || work.waitsOnMe) && (agentId.isNullOrBlank() || work.agentId == agentId)
    }

    /** The agents the items are with, in order of first appearance, named as the items name them. */
    fun agents(items: List<WorkItemSummary>): List<WorkAgent> =
        items.mapNotNull { it.agentId?.let { id -> WorkAgent(id, it.agentName ?: id) } }.distinctBy { it.id }
}

/** One piece of work and what was made for it (`INV-2762`). */
data class WorkNode(val work: WorkItemSummary, val children: List<WorkNode>)

/**
 * The breakdown of a piece of work by `parentId`: what was made for another hangs under it. The
 * contract's `GET /work?topLevelId=` gives everything under one top-level work; this puts it in its
 * tree. Nothing is dropped: a thing whose parent is not in the list stands on top, and a ring of
 * parents — bad data — stands on top too, cut where it is met.
 */
object WorkTree {
    /** The forest of [items]: what was made for nothing else stands on top. */
    fun forest(items: List<WorkItemSummary>): List<WorkNode> {
        val parentOf = items.associate { work ->
            work.id to work.parentId?.takeIf { parent -> parent.isNotBlank() && parent in itemsIds(items) }
        }
        // What nothing made for another stands on top — and so does a thing caught in a ring of parents.
        val roots = items.filter { work -> parentOf[work.id] == null || !leadsToATop(work.id, parentOf) }
        val visited = roots.map { it.id }.toMutableSet()
        return roots.map { node(it, items.groupBy { work -> parentOf[work.id] }, visited) }
    }

    /** The tree of [root] and everything under it in [items]. */
    fun of(root: WorkItemSummary, items: List<WorkItemSummary>): WorkNode {
        val byParent = items.groupBy { it.parentId?.takeIf { parent -> parent.isNotBlank() } }
        return node(root, byParent, mutableSetOf(root.id))
    }

    private fun itemsIds(items: List<WorkItemSummary>): Set<String> = items.map { it.id }.toSet()

    /** Whether following the parents of [id] arrives at a thing that was made for nothing else. */
    private fun leadsToATop(id: String, parentOf: Map<String, String?>): Boolean {
        var current: String = id
        val seen = mutableSetOf<String>()
        while (true) {
            val parent = parentOf[current] ?: return true
            if (!seen.add(current)) return false
            current = parent
        }
    }

    private fun node(
        work: WorkItemSummary,
        byParent: Map<String?, List<WorkItemSummary>>,
        visited: MutableSet<String>,
    ): WorkNode {
        // A level is ordered as it was asked for, the oldest first; of the same moment, the server's order stands.
        val children = byParent[work.id].orEmpty()
            .filter { it.id !in visited }
            .sortedWith(compareBy(nullsLast<String>()) { it.createdAt })
        visited += children.map { it.id }
        return WorkNode(work, children.map { child -> node(child, byParent, visited) })
    }
}
