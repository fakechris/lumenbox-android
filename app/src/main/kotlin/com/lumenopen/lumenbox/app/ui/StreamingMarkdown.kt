package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.conversation.MarkdownBlock
import com.lumenopen.lumenbox.conversation.MarkdownBlockParser

/** Cache only closed regions. A partial line can still become a table separator or a fence. */
internal class StreamingMarkdown {
    private var previous = ""
    private var lineStart = 0
    private var inFence = false
    private var tailStart = 0
    private val closed = mutableListOf<MarkdownBlock>()

    fun parse(source: String): List<MarkdownBlock> {
        if (!source.startsWith(previous)) {
            previous = ""
            closed.clear()
            lineStart = 0
            tailStart = 0
            inFence = false
        }
        var boundary = tailStart
        var newline = source.indexOfAny(lineBreaks, previous.length)
        while (newline >= 0) {
            val line = source.substring(lineStart, newline).trimStart()
            if (line.startsWith("```")) {
                inFence = !inFence
                boundary = if (inFence) lineStart else newline + 1
            } else if (!inFence && (line.isBlank() || heading.matches(line))) {
                boundary = newline + 1
            }
            lineStart = newline + 1
            newline = source.indexOfAny(lineBreaks, lineStart)
        }
        previous = source
        if (boundary > tailStart) {
            closed += MarkdownBlockParser.parse(source.substring(tailStart, boundary))
            tailStart = boundary
        }
        val tail = source.substring(tailStart)
        return closed + MarkdownBlockParser.parse(if (inFence) tail else previewLink(tail))
    }

    // Never invent a clickable destination. Leave code, escapes and closed links to CommonMark.
    private fun previewLink(tail: String): String {
        val end = tail.lastIndexOf("](")
        if (end < 0) return tail
        val start = tail.lastIndexOf('[', end)
        if (start < 0 || tail.getOrNull(start - 1) in listOf('!', '\\')) return tail
        val lineStart = tail.lastIndexOfAny(lineBreaks, start) + 1
        var delimiter = 0
        for (run in ticks.findAll(tail.substring(lineStart, start))) {
            val length = run.value.length
            if (delimiter == 0) delimiter = length else if (length == delimiter) delimiter = 0
        }
        if (delimiter != 0) return tail
        val destination = tail.substring(end + 2)
        val web = destination.isNotEmpty() && webSchemes.any { destination.startsWith(it, true) || it.startsWith(destination, true) }
        if (!web) return tail
        var depth = 0
        for (char in destination) {
            if (char.isWhitespace()) return tail
            if (char == '(') depth++
            if (char == ')') {
                if (depth == 0) return tail
                depth--
            }
        }
        return tail.substring(0, start) + tail.substring(start + 1, end)
    }

    private companion object {
        val lineBreaks = charArrayOf('\n', '\r')
        val ticks = Regex("`+")
        val webSchemes = listOf("http://", "https://")
        val heading = Regex("#{1,6} .*")
    }
}
