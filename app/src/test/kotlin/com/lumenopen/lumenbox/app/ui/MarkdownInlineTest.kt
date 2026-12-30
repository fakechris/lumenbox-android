package com.lumenopen.lumenbox.app.ui

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.lumenopen.lumenbox.conversation.AttachmentSummary
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.messageRoleFor
import com.lumenopen.lumenbox.conversation.MarkdownBlock
import com.lumenopen.lumenbox.conversation.MarkdownBlockParser
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MarkdownInlineTest {
    @Test
    fun onlyUnambiguousMessageScopedReferencesOpenOutsideOutbox() {
        val path = "/home/box/work/research/noop-noob/对比研究.md"
        val ref = com.lumenopen.lumenbox.generated.models.MessageFileReference(
            java.net.URI(null, null, path, null).toASCIIString(), "对比研究.md", "d1",
        )
        fun resolve(href: String) = reportFile(href, emptyList(), listOf(ref))
        assertEquals("d1", resolve(path)?.deliverableId)
        assertEquals("d1", resolve(ref.href)?.deliverableId)
        assertNull(resolve("$path?download"))
        assertNull(resolve("$path#fragment"))
        assertNull(resolve(path.replace("research", "reports")))
        assertNull(reportFile(path, emptyList()))
        assertNull(reportFile(path, emptyList(), listOf(ref, ref.copy(deliverableId = "d2"))))
    }

    private fun reportId(path: String, attachments: List<AttachmentSummary>) =
        reportFile(path, attachments)?.deliverableId

    @Test
    fun retainedChatCopyWorksWithoutABoardDeliverable() {
        val file = AttachmentSummary("at_file", "对比研究.md", "text/plain; charset=utf-8", attachmentId = "at_file")
        val first = CommittedMessage("first", "c", role = messageRoleFor("agent"), kind = "agent",
            createdAt = "", text = "报告文件已交付。", attachments = listOf(file))
        val path = "/home/box/work/chats/main/outbox/对比研究.md"
        val last = first.copy(id = "last", text = "[下载《Noop 与 Noob 对比研究》]($path)", attachments = emptyList())
        fun resolve(vararg messages: CommittedMessage) =
            reportFile(path, earlierReports(messages.toList() + last)[last.id].orEmpty())
        assertEquals(file, resolve(first))
        assertNull(resolve(first.copy(attachments = listOf(file.copy(unavailable = true)))))
        assertNull(resolve(first.copy(attachments = listOf(file.copy(attachmentId = null)))))
        assertNull(resolve(first, first.copy(id = "other", attachments = listOf(file.copy(attachmentId = "other")))))
        val missing = file.copy(id = "other", attachmentId = "other", unavailable = true)
        val newer = first.copy(id = "newer", attachments = listOf(missing))
        assertNull(resolve(first, newer))
        assertNull(resolve(newer, first))
        assertNull(resolve(first, newer.copy(attachments = listOf(missing.copy(attachmentId = null)))))
        assertNull(resolve(first, newer.copy(attachments = listOf(file.copy(unavailable = true)))))
        assertEquals(file, resolve(first, newer.copy(attachments = listOf(missing.copy(name = "other.md")))))
        assertNull(resolve(first, first.copy(id = "next", kind = "person")))
        assertNull(resolve(first.copy(conversationId = "other")))
    }

    @Test
    fun chinesePunctuationClosesStrongBeforeProse() {
        val text = renderInline("**核查范围：**源码。结论不变：**Noob 是 Noop 的 fork，强调团队。**本次仅静态核查。", null) { null }
        assertEquals("核查范围：源码。结论不变：Noob 是 Noop 的 fork，强调团队。本次仅静态核查。", text.text)
        assertEquals(listOf("核查范围：", "Noob 是 Noop 的 fork，强调团队。"), text.spanStyles
            .filter { it.item == strong }.map { text.text.substring(it.start, it.end) })
        assertEquals("**原文。**本次", renderInline("`**原文。**本次`", null) { null }.text)
    }

    @Test
    fun onlyUnambiguousEarlierAgentDeliveriesInThisTurnCanResolve() {
        val path = "/home/box/work/chats/fork/demo/outbox/对比研究.md"
        val file = AttachmentSummary("a", "对比研究.md", "text/markdown", deliverableId = "d", unavailable = true)
        val delivery = CommittedMessage("first", "c", role = messageRoleFor("agent"), kind = "agent",
            createdAt = "", text = "", attachments = listOf(file))
        val reply = delivery.copy(id = "last", text = "[下载《Noop 与 Noob 对比研究》]($path)", attachments = emptyList())
        fun resolve(vararg history: CommittedMessage, last: CommittedMessage = reply): String? {
            val previous = earlierReports(history.toList() + last)[last.id].orEmpty()
            return reportId(path, last.attachments + previous)
        }
        assertEquals("d", resolve(delivery, delivery.copy(id = "steps", kind = "steps")))
        for (kind in listOf("person", "notice", "teammate", "other")) {
            assertNull(resolve(delivery, delivery.copy(id = "boundary", kind = kind)))
        }
        assertNull(resolve(delivery, last = reply.copy(conversationId = "other")))
        val second = delivery.copy(id = "second", attachments = listOf(file.copy(deliverableId = "other")))
        assertNull(resolve(delivery, second))
        assertEquals("other", resolve(delivery, last = reply.copy(attachments = second.attachments)))
        assertNull(earlierReports(listOf(reply, delivery))[reply.id])
        assertNull(reportId(path.replace("demo", "%2e%2e"), listOf(file)))
        assertEquals("d", reportId(path.replace("对", "%E5%AF%B9"), listOf(file)))
    }

    @Test
    fun escapedProseAndEntitiesStayLiteralNextToCjkStrong() {
        val source = """\`literal\` \*\*原文：\*\* &#42;&#42;照录：&#42;&#42;。查看**核查范围：**源码"""
        val text = renderInline(source, null) { null }
        assertEquals("`literal` **原文：** **照录：**。查看核查范围：源码", text.text)
        assertEquals(listOf(strong), text.spanStyles.map { it.item })
    }

    @Test
    fun escapedOutboxAndBracketFilenameResolveEarlierDelivery() {
        val file = AttachmentSummary("a", "a[1]+b.md", "text/markdown", deliverableId = "d")
        val delivery = CommittedMessage("first", "c", role = messageRoleFor("agent"), kind = "agent",
            createdAt = "", text = "", attachments = listOf(file))
        val reply = delivery.copy(id = "last", text = """[下载](/home/box/work/chats/f/demo\/outbox\/a[1]+b.md)""",
            attachments = emptyList())
        val files = earlierReports(listOf(delivery, reply))[reply.id].orEmpty()
        val rendered = renderInline(reply.text, null) { path -> reportId(path, files)?.let { LinkAnnotation.Clickable(it, linkInteractionListener = {}) } }
        assertEquals("下载", rendered.text)
        assertEquals("d", (rendered.getLinkAnnotations(0, rendered.length).single().item as LinkAnnotation.Clickable).tag)
        val outbox = "/home/box/work/chats/f/demo/outbox/"
        assertEquals("d", reportId(outbox + "a[1]+b.md", listOf(file)))
        assertEquals("d", reportId(outbox + "a%5B1%5D+b.md", listOf(file)))
        assertNull(reportId(outbox + "nested%2Fa[1]+b.md", listOf(file)))
    }

    @Test
    fun mixedTextKeepsStylesLinksAndSearchOnVisibleOffsets() {
        val url = "https://example.org/details/a_(b)"
        val highlight = SpanStyle(fontWeight = FontWeight.Black)
        val text = renderInline("详见[公开资料]($url)与**要点**。*说明* `**code**`", SearchMark("资料", highlight)) {
            LinkAnnotation.Url(it)
        }
        assertEquals("详见公开资料与要点。说明 **code**", text.text)
        val link = text.getLinkAnnotations(0, text.length).single()
        assertEquals(url, (link.item as LinkAnnotation.Url).url)
        assertEquals("公开资料", text.text.substring(link.start, link.end))
        assertEquals(listOf("资料", "要点", "说明"), text.spanStyles
            .filter { it.item.fontFamily == null }.map { text.text.substring(it.start, it.end) })
        assertTrue(text.spanStyles.any { it.item.fontWeight == FontWeight.SemiBold })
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
        assertNull(reportId("file:$path", listOf(attachment)))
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
        assertEquals("**未完", renderInline("**未完", null) { null }.text)
    }

    @Test
    fun mathBeforeMarkdownEscapingRetainsSourceAndOffsets() {
        val display = """
            \[
            p=\arg\min_{k\in\{0,\ldots,9\}}
            \left(\sum_{j=1}^{54}W_{k,j}\phi_j(X)\right)
            \]
        """.trimIndent()
        val source = "**公式**\n$display\n其中 \\(\\phi(X)\\) 和 \$x_i\$，\$\$y^2\$\$"
        val result = renderInline(source, null) { null }
        val formulas = result.getStringAnnotations(MATH_TAG, 0, result.length)
        assertEquals(listOf(display, "\\(\\phi(X)\\)", "\$x_i\$", "\$\$y^2\$\$"),
            formulas.map { result.text.substring(it.start, it.end) })
    }

    @Test
    fun mathLeavesCodePricesEscapesAndSearchAlone() {
        for (source in listOf("`\\(x\\)`", "\$5 and \$10", "\\\$x\\\$", "\\[x", "\$\$x", "[a](https://example.org/\$x\$)")) {
            val result = renderInline(source, null) { null }
            assertTrue(result.getStringAnnotations(MATH_TAG, 0, result.length).isEmpty(), source)
        }
        val searched = renderInline("\\(x\\)", SearchMark("x", SpanStyle())) { null }
        assertEquals("\\(x\\)", searched.text)
        assertTrue(searched.getStringAnnotations(MATH_TAG, 0, searched.length).isEmpty())
    }
}
