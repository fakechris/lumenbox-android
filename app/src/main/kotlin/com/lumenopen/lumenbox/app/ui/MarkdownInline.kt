package com.lumenopen.lumenbox.app.ui

import android.widget.Toast
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.generated.models.MessageFileReference
import com.lumenopen.lumenbox.conversation.AttachmentSummary
import com.lumenopen.lumenbox.conversation.CommittedMessage
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.HardLineBreak
import org.commonmark.node.HtmlInline
import org.commonmark.node.Link
import org.commonmark.node.Node
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.parser.Parser
import org.commonmark.parser.beta.InlineContentParser
import org.commonmark.parser.beta.InlineContentParserFactory
import org.commonmark.parser.beta.InlineParserState
import org.commonmark.parser.beta.ParsedInline
import java.net.URI
import java.net.URLDecoder

// The streaming block splitter already owns headings, lists, tables and fences.
private val inlineParser = Parser.builder().enabledBlockTypes(emptySet())
    .customInlineContentParserFactory(MathParser)
    .customInlineContentParserFactory(CjkStrongParser)
    .build()

private val outbox = Regex("/home/box/work/chats/(?:[^/]+/)+outbox/([^/]+)")

private fun AttachmentSummary.reportIdentity(): String? {
    deliverableId?.takeIf { it.isNotBlank() }?.let { return "deliverable:$it" }
    if (name.substringAfterLast('.', "").lowercase() !in setOf("md", "markdown")) return null
    return attachmentId?.takeIf { it.isNotBlank() }?.let { "attachment:$it" }
}

internal fun AttachmentSummary.reportKey(): String? =
    reportIdentity()?.takeUnless { unavailable && deliverableId.isNullOrBlank() }

// A delivery can precede its prose, with tool steps between them. Never look ahead
// or carry files across a turn boundary. Local names shadow earlier deliveries.
internal fun earlierReports(messages: List<CommittedMessage>): Map<String, List<AttachmentSummary>> = buildMap {
    val files = mutableMapOf<String, AttachmentSummary>()
    var conversation: String? = null
    var snapshot = emptyList<AttachmentSummary>()
    fun reset() {
        files.clear()
        snapshot = emptyList()
    }
    for (message in messages) {
        if (message.pendingSend || message.conversationId != conversation) reset()
        conversation = message.conversationId
        if (message.pendingSend) continue
        when (message.kind) {
            "agent" -> {
                if (snapshot.isNotEmpty() && message.text.isNotBlank()) {
                    val local = message.attachments.mapTo(mutableSetOf()) { it.name }
                    put(message.id, if (local.isEmpty()) snapshot else snapshot.filterNot { it.name in local })
                }
                for (file in message.attachments) {
                    // An unavailable copy still makes a same-name link ambiguous.
                    val id = file.reportIdentity() ?: "unresolved:${file.name}"
                    if (files.put(id, file) != file) snapshot = emptyList()
                }
                if (files.isNotEmpty() && snapshot.isEmpty()) snapshot = files.values.toList()
            }
            "steps", "card", "question" -> Unit
            else -> reset()
        }
    }
}

private fun linkPath(path: String): String? {
    if (!path.startsWith("/") || path.startsWith("//") || '?' in path || '#' in path) return null
    val decoded = runCatching { URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
    if (path.count { it == '/' } != decoded.count { it == '/' } ||
        decoded.split('/').any { it == "." || it == ".." } || decoded.any { it.isISOControl() || it == '�' }
    ) return null
    return decoded
}

internal fun reportFile(
    path: String,
    attachments: List<AttachmentSummary>,
    references: List<MessageFileReference> = emptyList(),
): AttachmentSummary? {
    val decoded = linkPath(path) ?: return null
    if (references.isNotEmpty()) {
        val ref = references.singleOrNull { linkPath(it.href) == decoded } ?: return null
        if (ref.deliverableId.isBlank()) return null
        return AttachmentSummary(ref.deliverableId, ref.name, "application/octet-stream", deliverableId = ref.deliverableId)
    }
    // Compatibility for older hosts and standalone Tell copies without a work delivery.
    val name = outbox.matchEntire(decoded)?.groupValues?.get(1) ?: return null
    return attachments.singleOrNull { it.name == name }?.takeIf { it.reportKey() != null }
}

internal fun isWebLink(destination: String): Boolean {
    val uri = runCatching { URI(destination) }.getOrNull() ?: return false
    return uri.scheme?.lowercase() in setOf("https", "http") && uri.host != null && uri.rawUserInfo == null
}

// Extend only a complete, plain strong span with a CJK punctuation ending.
private object CjkStrongParser : InlineContentParserFactory, InlineContentParser {
    private const val closingPunctuation = "，。；：！？、）》」』”】"

    override fun getTriggerCharacters() = setOf('*')
    override fun create() = this

    override fun tryParse(state: InlineParserState): ParsedInline? {
        val scanner = state.scanner()
        val before = scanner.peekPreviousCodePoint()
        if (before == '*'.code || !scanner.next("**") || scanner.peek().isWhitespace()) return null
        if (Character.isLetterOrDigit(before) && !Character.isLetterOrDigit(scanner.peekCodePoint())) return null
        val start = scanner.position()
        var trailing = '\u0000'
        // Leave nested markup and incomplete streaming fragments to CommonMark.
        repeat(1024) {
            if (!scanner.hasNext()) return null
            val end = scanner.position()
            if (scanner.peek() == '*') {
                if (trailing !in closingPunctuation || !scanner.next("**") ||
                    !Character.isLetterOrDigit(scanner.peekCodePoint())
                ) return null
                return ParsedInline.of(StrongEmphasis("**").apply {
                    appendChild(Text(scanner.getSource(start, end).content))
                }, scanner.position())
            }
            trailing = scanner.peek()
            if (trailing in "\n\r\\`[]<>&_$") return null
            scanner.next()
        }
        return null
    }
}

internal fun renderInline(
    source: String,
    mark: SearchMark?,
    link: (String) -> LinkAnnotation?,
): AnnotatedString = buildAnnotatedString {
    // Keep literal search and double-backtick semantics.
    if (source.contains("``") ||
        (mark != null && source.contains(mark.needle, ignoreCase = true) && mark.needle.any { it in "*`[]()" })
    ) {
        append(readingText(source, mark))
        return@buildAnnotatedString
    }
    val document = inlineParser.parse(source)
    // Walk iteratively: a deeply nested message must not exhaust the UI stack.
    var node: Node? = document.firstChild
    val starts = ArrayDeque<Int>()
    while (node != null && node !== document) {
        val current = node
        starts.addLast(length)
        when (current) {
            is MathNode -> {
                val start = length
                append(current.source)
                if (mark != null && current.source.contains(mark.needle, ignoreCase = true)) {
                    mark.highlight(this, current.source)
                } else {
                    addStringAnnotation(MATH_TAG, current.delimiter, start, length)
                }
            }
            is Text -> appendProse(current.literal, mark)
            is HtmlInline -> appendProse(current.literal, mark)
            is Code -> {
                append(current.literal)
                mark?.highlight(this, current.literal)
            }
            is SoftLineBreak, is HardLineBreak -> append('\n')
        }
        if (current.firstChild != null) {
            node = current.firstChild
            continue
        }
        while (node != null && node !== document) {
            val start = starts.removeLast()
            if (start < length) {
                when (val end = node) {
                    is StrongEmphasis -> addStyle(strong, start, length)
                    is Emphasis -> addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, length)
                    is Code -> addStyle(inlineCode, start, length)
                    is Link -> when (val annotation = link(end.destination)) {
                        is LinkAnnotation.Url -> addLink(annotation, start, length)
                        is LinkAnnotation.Clickable -> addLink(annotation, start, length)
                        null -> Unit
                    }
                }
            }
            if (node.next != null) {
                node = node.next
                break
            }
            node = node.parent
        }
    }

}

@Composable
internal fun markdownInline(
    source: String,
    mark: SearchMark?,
    attachments: List<AttachmentSummary>,
    onReport: (AttachmentSummary) -> Unit,
    references: List<MessageFileReference>,
): AnnotatedString {
    val context = LocalContext.current
    val handler = LocalUriHandler.current
    val colors = MaterialTheme.colorScheme
    val callback = androidx.compose.runtime.rememberUpdatedState(onReport)
    return remember(source, mark, attachments, references, colors, context, handler) {
        val styles = TextLinkStyles(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline))
        renderInline(source, mark) { destination ->
            if (isWebLink(destination)) {
                LinkAnnotation.Url(destination, styles) {
                    runCatching { handler.openUri(destination) }.onFailure {
                        Toast.makeText(context, R.string.markdown_link_unavailable, Toast.LENGTH_SHORT).show()
                    }
                }
            } else {
                reportFile(destination, attachments, references)?.let { file ->
                    LinkAnnotation.Clickable(file.id, styles) { callback.value(file) }
                }
            }
        }
    }
}
