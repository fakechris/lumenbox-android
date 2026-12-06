package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.inbox.parseInstantOrNull
import java.time.Instant

/**
 * What the agent is working on, as the conversation shows it (INV-2761).
 *
 * The bar at the top of a conversation says what this agent has not finished, and of that what
 * waits on the person; a file in a message opens as the deliverable a piece of work handed over
 * under that name; a task named by its id in a message opens that task.
 */
object AgentWork {
    /** What is going on: how much work is unfinished, and how much of it waits on the person. */
    data class Summary(val underway: Int, val waiting: Int) {
        /** Nothing of this agent's work is left unfinished. */
        val isQuiet: Boolean get() = underway == 0
    }

    /** A task named in a message, and where its name stands in the text. */
    data class Mention(val work: WorkItemSummary, val start: Int, val endExclusive: Int)

    /**
     * Whether the work is over.
     *
     * Only a state this client knows as done or dropped is over: a state it does not know yet is
     * still going on, because the person is not to be told the work ended when it may not have.
     */
    fun isFinished(state: OpenEnum<WorkStateKind>): Boolean = when (state) {
        is OpenEnum.Known -> state.value == WorkStateKind.DONE || state.value == WorkStateKind.DROPPED
        is OpenEnum.Other -> false
    }

    /** The work that is not over yet, in the order the server gave it. */
    fun unfinished(work: List<WorkItemSummary>): List<WorkItemSummary> =
        work.filter { !isFinished(it.state) }

    /** What is going on: how much is unfinished, and how much of it waits on the person. */
    fun summary(work: List<WorkItemSummary>): Summary {
        val open = unfinished(work)
        return Summary(
            underway = open.size,
            waiting = open.count { it.waitsOnMe },
        )
    }

    /**
     * The deliverable a file in a message was handed over as.
     *
     * A message carries the name of a file and nothing else, so the name is what is matched:
     * the last part of the path, against the last part of the path of each deliverable's title.
     * The work of this conversation wins over the work of another one, and among equals the
     * newest deliverable wins. Nothing matched is nothing to open.
     */
    fun handedOver(
        fileNamed: String,
        work: List<WorkItemSummary>,
        conversationId: String?,
    ): DeliverableMetadata? {
        val wanted = lastPathSegment(fileNamed)
        if (wanted.isBlank()) return null
        val candidates = work.flatMap { item ->
            item.deliverables.filter { lastPathSegment(it.title) == wanted }.map { item to it }
        }
        val best = candidates.maxWithOrNull(
            compareBy<Pair<WorkItemSummary, DeliverableMetadata>> { it.first.conversationId == conversationId }
                .thenBy { parseInstantOrNull(it.second.createdAt) ?: Instant.MIN },
        )
        return best?.second
    }

    /**
     * The tasks a message names by their id.
     *
     * A name counts only as a whole word: the run of name characters around it has to be the id
     * and nothing else, so `t1` is not in `t12`. An id that reads like a plain word is not looked
     * for at all — `build` in a sentence is the word, not a task.
     *
     * Whether a name stands in a code block or in a link is the caller's business: this only
     * knows the text.
     */
    fun mentions(text: String, work: List<WorkItemSummary>): List<Mention> {
        if (text.isEmpty() || work.isEmpty()) return emptyList()
        val byId = LinkedHashMap<String, WorkItemSummary>()
        for (item in work) {
            if (readsAsAWord(item.id)) continue
            byId.putIfAbsent(item.id, item)
        }
        if (byId.isEmpty()) return emptyList()
        val found = mutableListOf<Mention>()
        var index = 0
        while (index < text.length) {
            if (!isNameCharacter(text[index])) {
                index++
                continue
            }
            val start = index
            while (index < text.length && isNameCharacter(text[index])) index++
            val run = text.substring(start, index)
            val named = byId[run] ?: continue
            found += Mention(named, start, index)
        }
        return found
    }

    /**
     * Whether the id reads like a word of the language rather than like a task's name: short, and
     * made of letters only.
     */
    fun readsAsAWord(id: String): Boolean = id.length < 8 && id.all { it.isLetter() }

    /** The last part of a path: what a file is called, wherever it was put. */
    private fun lastPathSegment(path: String): String = path.substringAfterLast('/')

    /**
     * A character that may be part of a task's name. Only the letters a name is written with
     * count, so that a name in a Chinese sentence is still a name and not part of the words
     * around it.
     */
    private fun isNameCharacter(character: Char): Boolean =
        character in 'a'..'z' ||
            character in 'A'..'Z' ||
            character in '0'..'9' ||
            character == '-' ||
            character == '_' ||
            character == '~'
}
