package com.lumenopen.lumenbox.share

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.ConversationCreationUndelivered
import com.lumenopen.lumenbox.conversation.ConversationCreationUnavailable
import com.lumenopen.lumenbox.conversation.ConversationOpeningNotAccepted
import com.lumenopen.lumenbox.conversation.ConversationStartMode
import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.conversation.LEGACY_CONVERSATION_PREFIX
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.conversation.LocalUploadAttachment
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/*
 * Another app hands something over — text, a link, pictures, a file — for an agent to take care of
 * (`INV-2276`). What comes in is not this app's to trust: it is looked at before it is read, and what
 * is read is put in the outbox for the worker to send. Nothing here talks to the installation: a share
 * made in a lift is as good as one made on Wi-Fi, it only leaves later.
 */

/** What another app handed over, as far as could be told without reading any of it. */
data class RawShare(
    val subject: String? = null,
    val text: String? = null,
    val streams: List<SharedStream> = emptyList(),
)

/**
 * One thing handed over as an address. A `content://` address does not say where it leads; [realPath]
 * is where it did lead once it was opened, when that could be told.
 */
data class SharedStream(
    val uri: String,
    val mimeType: String? = null,
    /** The name the other app put on it, when it put one. */
    val displayName: String? = null,
    val sizeBytes: Long? = null,
    val realPath: String? = null,
)

/** Why something that was shared does not go on. The words are the app's (`ShareWords.kt`). */
enum class ShareRejectionProblem {
    /** A `file://` address. Another app may not hand this app a path, whoever's file it names. */
    FILE_ADDRESS,
    /** Served by one of this app's own providers: a way to make this app read its own files out. */
    OWN_PROVIDER,
    /** It opens a file in this app's own private storage, whichever address was used to reach it. */
    PRIVATE_FILE,
    /** Neither a file nor a link. */
    UNSUPPORTED_ADDRESS,
    UNREADABLE,
    EMPTY_FILE,
    TOO_LARGE,
    /** An image past what an upload takes of an image — a smaller limit than a file's. */
    TOO_LARGE_IMAGE,
    TOO_MUCH_ALTOGETHER,
    /** More than a message may carry. */
    TOO_MANY,
}

data class ShareRejection(val name: String?, val problem: ShareRejectionProblem)

/**
 * A message carries at most ten attachments — that is the contract's — and one thing is kept within
 * what the contract's upload takes of it: an image 10 MB; a voice note or another file 20 MB, which
 * is more than this phone will read of one thing. The rest is this phone's guard.
 */
data class ShareLimits(
    val maxAttachments: Int = 10,
    /** A file that is not an image. */
    val maxFileBytes: Long = 16L * 1024 * 1024,
    val maxTotalBytes: Long = 48L * 1024 * 1024,
    /** An image: the upload's bytes are checked against it, and a message holding a larger one would stop at it. */
    val maxImageBytes: Long = 10L * 1000 * 1000,
)

/** What is to become of each thing handed over, in the order they came. */
sealed interface ShareStep {
    data class Keep(val stream: SharedStream) : ShareStep
    data class Refuse(val name: String?, val problem: ShareRejectionProblem) : ShareStep
}

class ShareIntakePlan(val text: String, val steps: List<ShareStep>) {
    /** What is to be read, in the order it came. */
    val toRead: List<SharedStream> get() = steps.filterIsInstance<ShareStep.Keep>().map { it.stream }
}

/** What came of reading one thing: its bytes, or why not. */
sealed interface StreamRead {
    val stream: SharedStream

    data class Read(override val stream: SharedStream, val bytes: ByteArray) : StreamRead
    data class Failed(override val stream: SharedStream, val problem: ShareRejectionProblem) : StreamRead
}

/** The share as a message: what was said, what was read, and what was left out and why. */
class ShareDraft(
    val text: String,
    val attachments: List<LocalUploadAttachment>,
    val rejections: List<ShareRejection>,
) {
    val isEmpty: Boolean get() = text.isBlank() && attachments.isEmpty()
}

object ShareIntake {
    /** The contract allows a name of 120 characters on an upload. */
    private const val MAX_NAME_LENGTH = 120

    /**
     * Decides what to do with everything handed over, before anything is read — of a share whose
     * files are known already. An address that names a file by path, or is served by this app, or
     * opens into this app's private directories, is refused: the app would otherwise be made to
     * read out what only it can reach. A link is not a file and goes into the text.
     *
     * Where an address leads is known only by opening it: of a share not known yet that is asked
     * as it goes, and only of what may still go on ([planInOrder]).
     */
    fun plan(
        share: RawShare,
        ownAuthorities: Set<String>,
        privateDirectories: List<String>,
        limits: ShareLimits = ShareLimits(),
    ): ShareIntakePlan {
        val links = mutableListOf<String>()
        val steps = mutableListOf<ShareStep>()
        var kept = 0
        var plannedBytes = 0L
        for (stream in share.streams) {
            when (val where = byAddress(stream, ownAuthorities)) {
                ByAddress.Link -> links += stream.uri.trim()
                is ByAddress.Refused -> steps += ShareStep.Refuse(fileName(stream), where.problem)
                ByAddress.MaybeFile -> {
                    val step = stepForAFile(stream, privateDirectories, limits, kept, plannedBytes)
                    if (step is ShareStep.Keep) {
                        kept += 1
                        plannedBytes += sizeOf(step.stream)
                    }
                    steps += step
                }
            }
        }
        return ShareIntakePlan(composeText(share.subject, share.text, links), steps)
    }

    /**
     * [plan] for a share whose files are not known yet. [describe] asks of what sent it — the name,
     * the size, and where the address really leads, which is known only by opening it. Asked one at
     * a time, and only of what may still go on: a link is no file, a thing refused by its address
     * is refused already, and past what a message carries no more is asked, whatever it is — an
     * eleventh file cannot go on, and is not waited on for it. And only while the reading is still
     * wanted: a sheet dismissed or covered meanwhile asks for nothing more.
     */
    suspend fun planInOrder(
        share: RawShare,
        ownAuthorities: Set<String>,
        privateDirectories: List<String>,
        limits: ShareLimits = ShareLimits(),
        describe: suspend (SharedStream) -> SharedStream,
    ): ShareIntakePlan {
        val links = mutableListOf<String>()
        val steps = mutableListOf<ShareStep>()
        var kept = 0
        var plannedBytes = 0L
        for (handedOver in share.streams) {
            when (val where = byAddress(handedOver, ownAuthorities)) {
                ByAddress.Link -> links += handedOver.uri.trim()
                is ByAddress.Refused -> steps += ShareStep.Refuse(fileName(handedOver), where.problem)
                ByAddress.MaybeFile -> {
                    // Past what a message carries nothing more is asked: not opened to learn where
                    // it leads, not asked how large it is.
                    if (kept >= limits.maxAttachments) {
                        steps += ShareStep.Refuse(fileName(handedOver), ShareRejectionProblem.TOO_MANY)
                        continue
                    }
                    currentCoroutineContext().ensureActive()
                    val step = stepForAFile(describe(handedOver), privateDirectories, limits, kept, plannedBytes)
                    if (step is ShareStep.Keep) {
                        kept += 1
                        plannedBytes += sizeOf(step.stream)
                    }
                    steps += step
                }
            }
        }
        return ShareIntakePlan(composeText(share.subject, share.text, links), steps)
    }

    /** How large [stream] says it is, as far as that can be told; nothing where it says nothing. */
    private fun sizeOf(stream: SharedStream): Long = stream.sizeBytes?.coerceAtLeast(0L) ?: 0L

    /**
     * What is to become of a file whose address says it may be one, as [stream] has it — by where
     * it leads, then by how many are kept already and how much room the share has left.
     */
    private fun stepForAFile(
        stream: SharedStream,
        privateDirectories: List<String>,
        limits: ShareLimits,
        kept: Int,
        plannedBytes: Long,
    ): ShareStep {
        val size = sizeOf(stream)
        val refusal = when {
            stream.realPath?.let { isInsidePrivateDirectory(it, privateDirectories) } == true -> ShareRejectionProblem.PRIVATE_FILE
            kept >= limits.maxAttachments -> ShareRejectionProblem.TOO_MANY
            size > limitFor(stream, limits) -> tooLargeFor(stream)
            plannedBytes + size > limits.maxTotalBytes -> ShareRejectionProblem.TOO_MUCH_ALTOGETHER
            else -> null
        }
        return if (refusal == null) ShareStep.Keep(stream) else ShareStep.Refuse(fileName(stream), refusal)
    }

    /**
     * What one thing may hold, by what it is: an image is held to what an upload takes of an image.
     * By the type it was handed over with, or — handed over as of no particular type — by the
     * one its address gave when asked.
     */
    fun limitFor(stream: SharedStream, limits: ShareLimits = ShareLimits()): Long =
        if (isImage(stream)) limits.maxImageBytes else limits.maxFileBytes

    /** What is said of [stream] when it holds more than one thing of its kind may. */
    fun tooLargeFor(stream: SharedStream): ShareRejectionProblem =
        if (isImage(stream)) ShareRejectionProblem.TOO_LARGE_IMAGE else ShareRejectionProblem.TOO_LARGE

    private fun isImage(stream: SharedStream): Boolean = stream.mimeType?.trim()?.startsWith("image/", ignoreCase = true) == true

    /**
     * Reads what the plan keeps, one after the other, each within what is left of the whole
     * share's room: nothing is read of a file the share has no room left for, where reading all
     * of them first would hold far more than may go on. The reader is told how many bytes it has
     * the room for and what to say when the file holds more than that — too large where one file's
     * own limit is what it passed, one of too many where it is what the share has left.
     *
     * One after the other, and only while the reading is still wanted: a sheet dismissed or covered
     * meanwhile opens nothing more.
     */
    suspend fun readWithin(
        plan: ShareIntakePlan,
        limits: ShareLimits,
        readOne: suspend (stream: SharedStream, room: Long, over: ShareRejectionProblem) -> StreamRead,
    ): List<StreamRead> {
        var left = limits.maxTotalBytes
        return plan.toRead.map { stream ->
            currentCoroutineContext().ensureActive()
            val one = limitFor(stream, limits)
            val room = minOf(one, left)
            val over = if (room == one) tooLargeFor(stream) else ShareRejectionProblem.TOO_MUCH_ALTOGETHER
            readOne(stream, room, over).also { if (it is StreamRead.Read) left -= it.bytes.size }
        }
    }

    /**
     * Puts the share together from what was read. What was not read, or was empty, or turned out
     * larger than its address said, is left out and said — in the order it came.
     */
    fun assemble(plan: ShareIntakePlan, reads: List<StreamRead>, limits: ShareLimits = ShareLimits()): ShareDraft {
        val attachments = mutableListOf<LocalUploadAttachment>()
        val rejections = mutableListOf<ShareRejection>()
        var totalBytes = 0L
        for (step in plan.steps) {
            when (step) {
                is ShareStep.Refuse -> rejections += ShareRejection(step.name, step.problem)
                is ShareStep.Keep -> {
                    val read = reads.firstOrNull { it.stream == step.stream }
                    val bytes = (read as? StreamRead.Read)?.bytes
                    val name = fileName(step.stream)
                    val refusal = when {
                        read is StreamRead.Failed -> read.problem
                        bytes == null -> ShareRejectionProblem.UNREADABLE
                        bytes.isEmpty() -> ShareRejectionProblem.EMPTY_FILE
                        bytes.size.toLong() > limitFor(step.stream, limits) -> tooLargeFor(step.stream)
                        totalBytes + bytes.size.toLong() > limits.maxTotalBytes -> ShareRejectionProblem.TOO_MUCH_ALTOGETHER
                        else -> null
                    }
                    if (refusal != null || bytes == null) {
                        rejections += ShareRejection(name, refusal ?: ShareRejectionProblem.UNREADABLE)
                    } else {
                        totalBytes += bytes.size.toLong()
                        attachments += LocalUploadAttachment(
                            localId = "share_${attachments.size}",
                            fileName = name,
                            mimeType = mimeType(step.stream),
                            bytes = bytes,
                        )
                    }
                }
            }
        }
        return ShareDraft(plan.text, attachments, rejections)
    }

    /**
     * Whether [path] is a file under one of [privateDirectories], whichever way the path was written:
     * a directory given either way round, `..` inside it, a trailing " (deleted)".
     * A path that is not absolute — the name of a pipe — is under none.
     */
    fun isInsidePrivateDirectory(path: String, privateDirectories: List<String>): Boolean {
        val target = segments(path) ?: return false
        return privateDirectories.any { directory ->
            val base = segments(directory) ?: return@any false
            base.size <= target.size && base.indices.all { target[it] == base[it] }
        }
    }

    /**
     * The one text that goes with the share. A browser gives a title and the address; the title goes
     * first unless the text already has it. What was handed over as a link is added as a line of its
     * own unless the text already says it.
     */
    fun composeText(subject: String?, text: String?, links: List<String>): String {
        val title = subject?.trim().orEmpty()
        val body = text?.trim().orEmpty()
        val lines = mutableListOf<String>()
        if (title.isNotEmpty() && (body.isEmpty() || !body.contains(title))) lines += title
        if (body.isNotEmpty()) lines += body
        // A link handed over as a link is its own address, to its last character: beside the other
        // links it is told by being the same one. What the title and the text say is another matter
        // — there an address ends where the writing round it shows it does.
        val said = lines.toList()
        val handedOver = mutableListOf<String>()
        for (link in links) {
            if (link !in handedOver && said.none { saysAddress(it, link) }) {
                lines += link
                handedOver += link
            }
        }
        return lines.joinToString("\n")
    }

    /** The marks an address may be made of after its letters and digits. */
    private const val ADDRESS_MARKS = "_-~/?&=#%@+([{"

    /** The sentence's own marks, which may also be the start of more of an address. */
    private const val SENTENCE_MARKS = ".,;:!?"

    /**
     * Whether [text] says [address] as an address of its own, and not only the start of a longer
     * one. An address ends where the writing round it shows it does: `https://example.com/a` is
     * said by `See https://example.com/a.`, by `(https://example.com/a)` and by
     * `看https://example.com/a这个`, and is not said by `https://example.com/a.html` nor by
     * `https://example.com/a2`. A letter or a digit written right before it makes it the tail of
     * another address, which is not saying it either.
     */
    fun saysAddress(text: String, address: String): Boolean {
        var at = text.indexOf(address)
        while (at >= 0) {
            val before = text.getOrNull(at - 1)
            if (before?.isLetterOrDigitInAnAddress() != true && !addressGoesOn(text, at + address.length, at)) return true
            at = text.indexOf(address, at + 1)
        }
        return false
    }

    /** Whether what is written from [from] goes on being part of the address that began at [start]. */
    private fun addressGoesOn(text: String, from: Int, start: Int): Boolean {
        val written = text.getOrNull(from) ?: return false
        if (written in SENTENCE_MARKS) {
            val next = text.getOrNull(from + 1) ?: return false
            return next.isLetterOrDigitInAnAddress() || next in ADDRESS_MARKS
        }
        if (written == ')') {
            // The address's own closing, when it opened one; else the sentence's.
            val soFar = text.substring(start, from)
            return soFar.count { it == '(' } >= soFar.count { it == ')' } + 1
        }
        return written.isLetterOrDigitInAnAddress() || written in ADDRESS_MARKS
    }

    private fun Char.isLetterOrDigitInAnAddress(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

    /**
     * The name an upload is given: what the other app called it, with what a name may not hold taken
     * out; else the last stretch of its address; else a word of this app's own. A name that has no
     * letter or digit in it is no name.
     */
    fun fileName(stream: SharedStream): String {
        fun clean(raw: String): String =
            raw.map { if (it.isISOControl() || it == '/' || it == '\\') '_' else it }.joinToString("").trim()
        val given = clean(stream.displayName.orEmpty()).takeIf { it.any { character -> character.isLetterOrDigit() } }
        val fromAddress = clean(stream.uri.trim().substringAfterLast('/').substringBefore('?').substringBefore('#'))
            .takeIf { it.any { character -> character.isLetterOrDigit() } }
        return (given ?: fromAddress ?: "attachment").take(MAX_NAME_LENGTH)
    }

    /**
     * Where a thing stands by its address alone, before anything is asked of what sent it. The
     * source is what is checked first: this app's own provider is refused, and nothing was opened.
     */
    private sealed interface ByAddress {
        data object Link : ByAddress

        /** A `content://` address not served by this app: a file, maybe — where it leads is known once it is opened. */
        data object MaybeFile : ByAddress

        data class Refused(val problem: ShareRejectionProblem) : ByAddress
    }

    private fun byAddress(stream: SharedStream, ownAuthorities: Set<String>): ByAddress {
        val uri = stream.uri.trim()
        val scheme = uri.substringBefore(':', "").lowercase()
        return when (scheme) {
            "content" ->
                if (ownAuthorities.any { it.equals(authority(uri), ignoreCase = true) }) {
                    ByAddress.Refused(ShareRejectionProblem.OWN_PROVIDER)
                } else {
                    ByAddress.MaybeFile
                }
            "file" -> ByAddress.Refused(ShareRejectionProblem.FILE_ADDRESS)
            "http", "https" -> ByAddress.Link
            else -> ByAddress.Refused(ShareRejectionProblem.UNSUPPORTED_ADDRESS)
        }
    }

    private fun authority(uri: String): String =
        uri.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')

    /** The path's directories from the root, `.` dropped and `..` resolved; null when it is not absolute. */
    private fun segments(path: String): List<String>? {
        if (!path.startsWith("/")) return null
        val segments = mutableListOf<String>()
        for (raw in path.trim().split('/')) {
            when (raw) {
                "", "." -> Unit
                ".." -> if (segments.isEmpty()) return null else segments.removeAt(segments.size - 1)
                else -> segments += raw
            }
        }
        return segments
    }

    private fun mimeType(stream: SharedStream): String =
        stream.mimeType?.trim()?.takeIf { it.isNotEmpty() && !it.contains('*') } ?: "application/octet-stream"
}

/** Where a share is going. */
sealed interface ShareTarget {
    /** To an agent: its own conversation, the one it is opened by. */
    data class Agent(val agentId: String, val agentName: String? = null) : ShareTarget

    /** Into a conversation that is already there. */
    data class Conversation(val conversationId: String) : ShareTarget
}

enum class ShareSendProblem {
    NOTHING_TO_SHARE,
    AGENT_REQUIRED,
    /** This installation does not take a new conversation, so an agent with none cannot be written to. */
    CANNOT_START_CONVERSATION,
    /** The installation answered and would not have it. */
    REFUSED,
    /** This phone's storage did not take the share, so nothing is in the outbox to carry. */
    NOT_SAVED,
    /**
     * The place picked is one the other members with access to the agent read, and the sheet did not
     * say so when the send was pressed (`INV-2901`): nothing is staged. The sheet looks again and
     * says it; the person sends again.
     */
    OTHERS_CAN_READ_NOW,
    /** Longer than one message may hold — the contract's 20,000 characters: nothing is staged, and nothing is cut. */
    TOO_LONG,
    /**
     * The conversation picked is one this phone has learned it may not write in: nothing is staged,
     * and another place is to be picked.
     */
    CANNOT_WRITE_THERE,
}

class ShareSendException(val problem: ShareSendProblem, cause: Throwable? = null) :
    IllegalStateException("share-send: ${problem.name}", cause)

enum class ShareSendState {
    SENT,
    /**
     * In the outbox: it goes when the installation can be reached. Whether the installation then takes
     * it is told on the message itself, in the conversation.
     */
    WAITING_FOR_CONNECTION,
}

/** How the sending went, and the conversation it went to. */
data class ShareSendOutcome(val conversationId: String, val state: ShareSendState)

/**
 * Whether a share to an agent is read by the other members with access to that agent (`INV-2901`).
 * Of an organisation a share goes to the agent's own conversation: the one this phone knows of
 * ([ownConversationKnown]), or — it knows of none — the one the opening makes, when that is where
 * the installation opens one ([opensInOwnConversation]). The sheet's list and the send both go by
 * this, so what the sheet says of a place is what the send holds it to.
 */
fun shareToAnAgentIsReadByOthers(isOrganisation: Boolean, ownConversationKnown: Boolean, opensInOwnConversation: Boolean): Boolean =
    isOrganisation && (ownConversationKnown || opensInOwnConversation)

/**
 * Puts a share in the outbox for an agent or a conversation.
 *
 * An agent with a conversation of its own gets one message, text and files together. An agent with
 * none gets its conversation opened by the text, and the files follow as the next message: the
 * contract's way of opening a conversation carries text alone. When nothing answers just now, both
 * wait — the files behind the conversation's local name, and move to its real one when it is made.
 */
class ShareIntakeSender(
    private val conversations: ConversationAndBoardCoordinator,
    private val lightManagement: LightManagementCoordinator,
    /** Of an organisation, where the other members with access to an agent read its own conversation (`INV-2901`). */
    private val isOrganisation: Boolean,
    private val onStaging: (String) -> Unit = {},
) {
    /**
     * [text] is the share's text with anything the person added. [blankText] replaces it when there
     * is none and files are going to an agent that has no conversation yet: opening one takes words.
     *
     * [saidOthersRead] is whether the person was told that the other members with access to the
     * agent read where a share to it goes (`INV-2901`) — the sheet says so where the place is
     * picked. Where the share goes and who reads it are decided here together, from one reading of
     * the cache: the place is taken as it is at the send, not only as the sheet had it when it was
     * made. A share that goes to the agent's own conversation of an organisation, and was not said
     * to, has nothing staged for it ([ShareSendProblem.OTHERS_CAN_READ_NOW]).
     *
     * Nothing is staged that the installation would only refuse, and stop the queue at
     * (`INV-2276`): a message past the 20,000 characters one may hold
     * ([ShareSendProblem.TOO_LONG]), or one for a conversation this phone's cache says this
     * credential may not write in ([ShareSendProblem.CANNOT_WRITE_THERE]).
     */
    suspend fun send(
        target: ShareTarget,
        text: String,
        saidOthersRead: Boolean,
        attachments: List<LocalUploadAttachment> = emptyList(),
        blankText: String = "",
    ): ShareSendOutcome {
        val message = text.trim()
        if (message.isEmpty() && attachments.isEmpty()) throw ShareSendException(ShareSendProblem.NOTHING_TO_SHARE)
        if (message.length > MAX_MESSAGE_CHARS) throw ShareSendException(ShareSendProblem.TOO_LONG)
        return when (target) {
            is ShareTarget.Conversation -> {
                // As this phone's cache has the conversation now: one it has learned this credential
                // may not write in is not written in. One it may, and one it has not heard of, go on.
                if (conversations.readCachedConversations().any { it.id == target.conversationId && !it.canWrite }) {
                    throw ShareSendException(ShareSendProblem.CANNOT_WRITE_THERE)
                }
                sendInto(target.conversationId, message, attachments)
            }
            is ShareTarget.Agent -> {
                if (target.agentId.isBlank()) throw ShareSendException(ShareSendProblem.AGENT_REQUIRED)
                val own = ownConversationOf(target.agentId)
                if (own != null) {
                    // Into the conversation of the agent's that this phone knows of: where it goes and
                    // who reads it from this one reading — of an organisation, the other members with
                    // access to the agent read it.
                    if (!saidOthersRead && shareToAnAgentIsReadByOthers(isOrganisation, ownConversationKnown = true, opensInOwnConversation = false)) {
                        throw ShareSendException(ShareSendProblem.OTHERS_CAN_READ_NOW)
                    }
                    sendInto(own.id, message, attachments)
                } else {
                    openThenSend(target, message, attachments, blankText, saidOthersRead)
                }
            }
        }
    }

    /**
     * The agent's own conversation as this phone knows it: the `main` one that changed last, among
     * those this credential may write in. What the phone has not heard of is not decided here — the
     * opening request goes to the agent's own conversation on the installation either way.
     */
    private fun ownConversationOf(agentId: String): ConversationSummary? =
        conversations.readCachedConversations()
            .filter { it.agentId == agentId && it.kind == "main" && it.canWrite }
            .maxByOrNull { runCatching { Instant.parse(it.updatedAt.orEmpty()) }.getOrDefault(Instant.MIN) }

    private suspend fun sendInto(conversationId: String, message: String, attachments: List<LocalUploadAttachment>): ShareSendOutcome {
        val key = "cmsg_${UUID.randomUUID()}"
        onStaging(key)
        val sent = conversations.sendMessageWithAttachments(conversationId, message, attachments, explicitClientMessageId = key)
        val state = if (sent.pendingSend) ShareSendState.WAITING_FOR_CONNECTION else ShareSendState.SENT
        return ShareSendOutcome(conversationId, state)
    }

    private suspend fun openThenSend(
        agent: ShareTarget.Agent,
        message: String,
        attachments: List<LocalUploadAttachment>,
        blankText: String,
        saidOthersRead: Boolean,
    ): ShareSendOutcome {
        val opening = message.ifEmpty { blankText.trim() }
        if (opening.isEmpty()) throw ShareSendException(ShareSendProblem.NOTHING_TO_SHARE)
        if (opening.length > MAX_MESSAGE_CHARS) throw ShareSendException(ShareSendProblem.TOO_LONG)
        val clientKey = "cconv_${UUID.randomUUID()}"
        onStaging(clientKey)
        val waiting = "$LEGACY_CONVERSATION_PREFIX$clientKey"
        // One step, to its end, whatever happens to the caller while it goes. The files wait under
        // the local name until the opening's own record says what carries them — and only the
        // outbox's worker moves them after that. Should the sheet be made again or dismissed under
        // this, the files must not be left waiting with no record to carry them: so the caller's
        // stopping stops nothing here, and what could not be put in is taken back in the same step.
        return when (val put = withContext(NonCancellable) { putFilesAndOpening(agent, opening, attachments, clientKey, waiting, saidOthersRead) }) {
            Put.Waiting -> ShareSendOutcome(waiting, ShareSendState.WAITING_FOR_CONNECTION)
            is Put.Opened -> {
                val staged = put.staged
                if (staged == null) {
                    ShareSendOutcome(put.conversation.id, ShareSendState.SENT)
                } else {
                    // The opening made the conversation, and the files moved to it with it. They go now,
                    // as any message does; whether they went is read off the message itself.
                    conversations.flushPendingConversationsQueue()
                    val went = conversations.readCachedMessages(put.conversation.id)
                        .none { it.clientMessageId == staged.clientMessageId && it.pendingSend }
                    ShareSendOutcome(put.conversation.id, if (went) ShareSendState.SENT else ShareSendState.WAITING_FOR_CONNECTION)
                }
            }
        }
    }

    /** How the files and the opening were put in the outbox. */
    private sealed interface Put {
        /** Nothing answers: the opening waits its turn, and the files wait behind it. */
        data object Waiting : Put

        /** The conversation is open and the files moved to it; [staged] names the message they wait as. */
        class Opened(val conversation: ConversationSummary, val staged: CommittedMessage?) : Put
    }

    private suspend fun putFilesAndOpening(
        agent: ShareTarget.Agent,
        opening: String,
        attachments: List<LocalUploadAttachment>,
        clientKey: String,
        waiting: String,
        saidOthersRead: Boolean,
    ): Put {
        // The files go under the conversation's local name before there is anything that could open
        // the conversation. So whatever opens it, and whenever — this call, or the outbox's worker in
        // the middle of it — finds them there and moves them along; and should they not go in at all,
        // nothing has been saved yet: no opening is left behind without them.
        val staged = if (attachments.isEmpty()) {
            null
        } else {
            sendInto(waiting, "", attachments)
            // The message as it waits under the local name, to know it again where it goes.
            conversations.readCachedMessages(waiting).lastOrNull { it.pendingSend }
        }
        val opened = try {
            lightManagement.createConversation(
                primaryAgentId = agent.agentId,
                primaryAgentName = agent.agentName,
                initialText = opening,
                explicitClientConversationKey = clientKey,
                // Where the opening goes is decided under the coordinator's lock, from the one reading
                // of the mode that picks the way it is opened: an opening that would go to the agent's
                // own conversation of an organisation is not made unword.
                openingIsAccepted = { mode ->
                    saidOthersRead || !shareToAnAgentIsReadByOthers(
                        isOrganisation,
                        ownConversationKnown = false,
                        opensInOwnConversation = mode == ConversationStartMode.SEND_TO_AGENT,
                    )
                },
            )
        } catch (_: ConversationCreationUndelivered) {
            // Nothing answered — or the outbox answered first, and the conversation is open already.
            // The opening words wait their turn; the files wait under the local name, and follow.
            return Put.Waiting
        } catch (_: ConversationOpeningNotAccepted) {
            // Nothing was opened, and nothing is left waiting for it: the sheet looks again, and the
            // person sends again.
            staged?.let { lightManagement.takeBackWhatWaitsUnder(waiting) }
            throw ShareSendException(ShareSendProblem.OTHERS_CAN_READ_NOW)
        } catch (err: ConversationCreationUnavailable) {
            staged?.let { lightManagement.takeBackWhatWaitsUnder(waiting) }
            throw ShareSendException(ShareSendProblem.CANNOT_START_CONVERSATION, err)
        } catch (err: ApiEnvelopeException) {
            staged?.let { lightManagement.takeBackWhatWaitsUnder(waiting) }
            throw ShareSendException(ShareSendProblem.REFUSED, err)
        } catch (err: com.lumenopen.lumenbox.conversation.LightManagementException) {
            staged?.let { lightManagement.takeBackWhatWaitsUnder(waiting) }
            throw ShareSendException(ShareSendProblem.REFUSED, err)
        } catch (err: CancellationException) {
            throw err
        } catch (err: Exception) {
            // The opening did not go through for a reason of this phone's own — its record could not
            // be written. Nothing waits for an opening that never was: not its files, nor the words.
            staged?.let { lightManagement.takeBackWhatWaitsUnder(waiting) }
            throw ShareSendException(ShareSendProblem.NOT_SAVED, err)
        }
        return Put.Opened(opened, staged)
    }

    companion object {
        /** The contract's `SendMessage.text`: at most this many characters. */
        private const val MAX_MESSAGE_CHARS = 20_000
    }
}
