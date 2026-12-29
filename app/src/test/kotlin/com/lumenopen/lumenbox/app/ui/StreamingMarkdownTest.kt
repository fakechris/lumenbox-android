package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.conversation.MarkdownBlockParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class StreamingMarkdownTest {
    @Test
    fun incrementalBlocksMatchFullParseAtEverySplit() {
        val stream = StreamingMarkdown()
        val source = "# Intro\r\n\r\n[reference](relative/path)\n\n" +
            "- one\n- two\n\n| A | B |\n| --- | --- |\n| 1 | 2 |\n\n" +
            "```kt\nval x = 1\n\n# not a heading\n```\nEnd"
        for (n in 0..source.length) {
            val input = source.take(n)
            assertEquals(MarkdownBlockParser.parse(input), stream.parse(input), "at $n")
        }
        for (replacement in listOf("new\n\ntext", "new\n\nother", "", source)) {
            assertEquals(MarkdownBlockParser.parse(replacement), stream.parse(replacement))
        }
    }

    @Test
    fun unfinishedWebLinksShowOnlyTheLabelWithoutCreatingATarget() {
        val stream = StreamingMarkdown()
        val url = "https://example.org/" + "path/".repeat(25) + "a_(b)"
        val prefix = "See [reference]("
        for (n in 1..url.length) {
            assertEquals(MarkdownBlockParser.parse("See reference"), stream.parse(prefix + url.take(n)))
        }
        val link = "$prefix$url)"
        assertEquals(MarkdownBlockParser.parse(link), stream.parse(link))
        for (input in listOf("literal $prefix$url next", "``$prefix$url``", "`$prefix$url", "```\n$prefix$url", "\\[reference]($url")) {
            assertEquals(MarkdownBlockParser.parse(input), stream.parse(input))
        }
    }

    @Test
    fun mixedLineBreaksKeepFencesInSync() {
        val stream = StreamingMarkdown()
        val source = "```\rold\r```\n\n```\nnew\r\n\nmore"
        for (n in 0..source.length) {
            val input = source.take(n)
            assertEquals(MarkdownBlockParser.parse(input), stream.parse(input))
        }
    }

    @Test
    fun tenCharacterDeltasReuseFinishedBlocks() {
        val stream = StreamingMarkdown()
        val prefix = "# Intro\n\nParagraph\n\n- one\n- two\n\n```\ncode\n```\n"
        val fixed = stream.parse(prefix)
        val answer = (1..20).joinToString("\n\n") {
            "正文".repeat(160) + "[参考 $it](https://example.org/" + "path/".repeat(12) + ")"
        }
        for (n in 0..answer.length step 10) {
            val next = stream.parse(prefix + answer.take(n))
            fixed.forEachIndexed { i, block -> assertSame(block, next[i]) }
        }
    }
}
