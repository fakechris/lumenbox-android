package com.lumenopen.lumenbox.inbox

import com.lumenopen.lumenbox.contract.InboxDecisionItem
import java.time.Instant
import java.time.OffsetDateTime

/**
 * What is waiting on the person, in one order (INV-2761).
 *
 * The first-screen box (INV-2760 reuses this), the need dock and the `Needs you` list all rank
 * the same way, so nobody sorts on their own and the same item is not first in one place and
 * last in another.
 *
 * The order is what the person owes first: a yes or a no (a tool call about to leave the box, a
 * draft about to be sent), then a question asked in words, then everything else — something to
 * know, not something to answer now. Within one level, what runs out first comes first.
 */
object NeedsYouOrdering {
    /** What the item is waiting for; the order of the names is the order of the priority. */
    enum class Level {
        /** `kind: approval` or `kind: outbox`: yes or no. */
        CONFIRMATION,

        /** `kind: question`: words. */
        QUESTION,

        /** Everything else, `paused` among it: something to know. */
        REST,
    }

    /**
     * Where an item stands among the things waiting on the person: its [level], and the
     * [deadline] it runs out at when it has one.
     *
     * The earlier deadline comes first; an item without a deadline comes after one with a
     * deadline of the same level, because a clock is running on the other.
     */
    data class Rank(val level: Level, val deadline: Instant?) : Comparable<Rank> {
        override fun compareTo(other: Rank): Int {
            val byLevel = level.compareTo(other.level)
            if (byLevel != 0) return byLevel
            return when {
                deadline == null && other.deadline == null -> 0
                deadline == null -> 1
                other.deadline == null -> -1
                else -> deadline.compareTo(other.deadline)
            }
        }
    }

    /**
     * What the item is waiting for.
     *
     * The kind is read from the wire item, not from the view it became: a `paused` chain is
     * something to know about, not a question to answer now.
     */
    fun levelOf(item: InboxDecisionItem): Level = when (item.wire.kind) {
        "approval", "outbox" -> Level.CONFIRMATION
        "question" -> Level.QUESTION
        else -> Level.REST
    }

    /** Where the item stands, with the clock it runs out at when it has one. */
    fun rankOf(item: InboxDecisionItem): Rank = Rank(levelOf(item), parseInstantOrNull(item.deadline))

    /**
     * The items in order. The sort is stable: items of the same rank keep the order they came
     * in, so the server's own order still decides between two equal ones.
     */
    fun sorted(items: List<InboxDecisionItem>): List<InboxDecisionItem> = sortedBy(items) { it }

    /**
     * Other things that hold an item — an item with the installation it came from (INV-2760) —
     * in the same order, by the same ranks: the box over every installation and the list of one
     * installation do not differ in what comes first.
     */
    fun <T> sortedBy(values: List<T>, itemOf: (T) -> InboxDecisionItem): List<T> =
        values.map { it to rankOf(itemOf(it)) }.sortedBy { it.second }.map { it.first }

    /** The item that waits tightest, or nothing when nothing waits. */
    fun tightest(items: List<InboxDecisionItem>): InboxDecisionItem? = sorted(items).firstOrNull()
}

/** So that `com.lumenopen.lumenbox.inbox.Level` names the same thing as [NeedsYouOrdering.Level]. */
typealias Level = NeedsYouOrdering.Level

/** So that `com.lumenopen.lumenbox.inbox.Rank` names the same thing as [NeedsYouOrdering.Rank]. */
typealias Rank = NeedsYouOrdering.Rank

/** What the item is waiting for; see [NeedsYouOrdering.levelOf]. */
fun levelOf(item: InboxDecisionItem): Level = NeedsYouOrdering.levelOf(item)

/** Where the item stands; see [NeedsYouOrdering.rankOf]. */
fun rankOf(item: InboxDecisionItem): Rank = NeedsYouOrdering.rankOf(item)

/** The items in order; see [NeedsYouOrdering.sorted]. */
fun sorted(items: List<InboxDecisionItem>): List<InboxDecisionItem> = NeedsYouOrdering.sorted(items)

/** The item that waits tightest; see [NeedsYouOrdering.tightest]. */
fun tightest(items: List<InboxDecisionItem>): InboxDecisionItem? = NeedsYouOrdering.tightest(items)

/**
 * The deadline as an instant. A deadline that cannot be read is no deadline: the item is ranked
 * as if the clock were not running on it.
 */
internal fun parseInstantOrNull(raw: String?): Instant? {
    if (raw.isNullOrBlank()) return null
    return runCatching { OffsetDateTime.parse(raw).toInstant() }.getOrNull()
        ?: runCatching { Instant.parse(raw) }.getOrNull()
}
