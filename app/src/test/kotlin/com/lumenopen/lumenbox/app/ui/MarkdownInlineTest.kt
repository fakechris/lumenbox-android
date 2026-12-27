package com.lumenopen.lumenbox.app.ui

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.lumenopen.lumenbox.conversation.AttachmentSummary
import com.lumenopen.lumenbox.conversation.MarkdownBlock
import com.lumenopen.lumenbox.conversation.MarkdownBlockParser
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MarkdownInlineTest {
    @Test
    fun mixedTextKeepsStylesLinksAndSearchOnVisibleOffsets() {
        val url = "https://example.org/details/a_(b)"
        val highlight = SpanStyle(fontWeight = FontWeight.Black)
        val text = renderInline("详见[公开资料]($url)与**要点**。*说明* `**code**`", "资料与要", highlight) {
            LinkAnnotation.Url(it)
        }
        assertEquals("详见公开资料与要点。说明 **code**", text.text)
        val link = text.getLinkAnnotations(0, text.length).single()
        assertEquals(url, (link.item as LinkAnnotation.Url).url)
        assertEquals("公开资料", text.text.substring(link.start, link.end))
        assertEquals(listOf("要点", "说明", "资料与要"), text.spanStyles
            .filter { it.item.fontFamily == null }.map { text.text.substring(it.start, it.end) })
        assertTrue(text.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        assertTrue(text.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
    }

    @Test
    fun onlyWebAndUnambiguousMessageReportsCanOpen() {
        val path = "/home/box/work/chats/fork/demo/outbox/示例报告.md"
        val attachment = AttachmentSummary("a", "示例报告.md", "text/markdown", deliverableId = "d")
        assertEquals("d", reportId(path, listOf(attachment)))
        assertNull(reportId(path, listOf(attachment, attachment.copy(id = "b"))))
        assertNull(reportId(path, emptyList()))
        assertNull(reportId(path.replace("demo", ".."), listOf(attachment)))
        assertNull(reportId("/tmp/示例报告.md", listOf(attachment)))
        listOf("javascript:alert(1)", "https://", "file:///etc", "intent://a", "https://a@b", path)
            .forEach { assertFalse(isWebLink(it)) }
        assertTrue(isWebLink("https://example.org/"))
    }

    @Test
    fun rulesDoNotConsumeCodeOrStreamingFragments() {
        val blocks = MarkdownBlockParser.parse("前文\n---\n```\n---")
        assertEquals(MarkdownBlock.Divider, blocks[1])
        assertEquals(MarkdownBlock.CodeFence(null, "---"), blocks.last())
        assertEquals("**未完", renderInline("**未完", null, SpanStyle()) { null }.text)
    }
}
