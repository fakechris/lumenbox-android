package com.lumenopen.lumenbox.app.ui

import org.commonmark.node.CustomNode
import org.commonmark.parser.beta.InlineContentParser
import org.commonmark.parser.beta.InlineContentParserFactory
import org.commonmark.parser.beta.InlineParserState
import org.commonmark.parser.beta.ParsedInline

internal const val MATH_TAG = "latex"

internal class MathNode(val source: String, val delimiter: String) : CustomNode()

// Run before CommonMark consumes backslash escapes, but not inside code or link targets.
internal object MathParser : InlineContentParserFactory, InlineContentParser {
    override fun getTriggerCharacters() = setOf('\\', '$')
    override fun create() = this

    override fun tryParse(state: InlineParserState): ParsedInline? {
        val scanner = state.scanner()
        val start = scanner.position()
        val opening = when {
            scanner.next("\\[") -> "\\["
            scanner.next("\\(") -> "\\("
            scanner.next("$$") -> "$$"
            scanner.next('$') && !scanner.peek().isWhitespace() -> "$"
            else -> return null
        }
        val closing = when (opening) {
            "\\[" -> "\\]"
            "\\(" -> "\\)"
            else -> opening
        }
        val display = opening == "\\[" || opening == "$$"
        // Bound lookahead on partial streaming input.
        repeat(1024) {
            if (!scanner.hasNext() || (!display && scanner.peek() == '\n')) return null
            val previous = scanner.peekPreviousCodePoint()
            if (scanner.next(closing)) {
                if (opening == "$" && (Character.isWhitespace(previous) || scanner.peek().isDigit())) return null
                val end = scanner.position()
                val source = scanner.getSource(start, end).content
                if (source.drop(opening.length).dropLast(closing.length).isBlank()) return null
                return ParsedInline.of(MathNode(source, opening), end)
            }
            if (scanner.next('\\') && !scanner.hasNext()) return null
            scanner.next()
        }
        return null
    }
}
