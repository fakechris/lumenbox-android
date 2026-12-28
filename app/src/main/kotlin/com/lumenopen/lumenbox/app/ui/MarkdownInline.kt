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
import com.lumenopen.lumenbox.conversation.AttachmentSummary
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
import java.net.URI

// The streaming block splitter already owns headings, lists, tables and fences.
private val inlineParser = Parser.builder().enabledBlockTypes(emptySet())
    .customInlineContentParserFactory(MathParser).build()

private val outbox = Regex("/home/box/work/chats/(?:[^/]+/)+outbox/([^/]+)")

internal fun reportId(path: String, attachments: List<AttachmentSummary>): String? {
    val name = outbox.matchEntire(path)?.groupValues?.get(1) ?: return null
    if (path.split('/').any { it == "." || it == ".." }) return null
    return attachments.singleOrNull { it.name == name }?.deliverableId?.takeIf { it.isNotBlank() }
}

internal fun isWebLink(destination: String): Boolean {
    val uri = runCatching { URI(destination) }.getOrNull() ?: return false
    return uri.scheme?.lowercase() in setOf("https", "http") && uri.host != null && uri.rawUserInfo == null
}

internal fun renderInline(
    source: String,
    mark: SearchMark?,
    link: (String) -> LinkAnnotation?,
): AnnotatedString = buildAnnotatedString {
    // Keep the existing literal search, escape and double-backtick semantics.
    if (source.contains("\\*") || source.contains("``") ||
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
    onReport: (String) -> Unit,
): AnnotatedString {
    val context = LocalContext.current
    val handler = LocalUriHandler.current
    val colors = MaterialTheme.colorScheme
    val callback = androidx.compose.runtime.rememberUpdatedState(onReport)
    return remember(source, mark, attachments, colors, context, handler) {
        val styles = TextLinkStyles(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline))
        renderInline(source, mark) { destination ->
            if (isWebLink(destination)) {
                LinkAnnotation.Url(destination, styles) {
                    runCatching { handler.openUri(destination) }.onFailure {
                        Toast.makeText(context, R.string.markdown_link_unavailable, Toast.LENGTH_SHORT).show()
                    }
                }
            } else {
                reportId(destination, attachments)?.let { id ->
                    LinkAnnotation.Clickable(id, styles) { callback.value(id) }
                }
            }
        }
    }
}
