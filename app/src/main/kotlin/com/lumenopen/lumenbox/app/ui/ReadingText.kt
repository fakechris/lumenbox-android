package com.lumenopen.lumenbox.app.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em

// Only complete, single-line spans. Keep incomplete streaming tokens visible.
private val inlineMarkup = Regex("""(?<![\\`])`([^`\n]+)`(?!`)|(?<![\\*])\*\*(?!\s)([^*`\n]+)(?<!\s)\*\*(?!\*)""")
private val inlineCode = SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.9.em)
private val strong = SpanStyle(fontWeight = FontWeight.SemiBold)
private val boundary = SpanStyle(letterSpacing = 0.14.em)

private fun Char.isLatinOrDigit() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
private fun Char.isHan() = this in '\u3400'..'\u4dbf' || this in '\u4e00'..'\u9fff'

// Track the Han glyph, not the identifier. No synthetic spaces in search or accessibility text.
private fun AnnotatedString.Builder.appendProse(value: String) {
    val start = length
    append(value)
    for (i in value.indices) {
        if (!value[i].isHan()) continue
        if (value.getOrNull(i - 1)?.isLatinOrDigit() == true || value.getOrNull(i + 1)?.isLatinOrDigit() == true) {
            addStyle(boundary, start + i, start + i + 1)
        }
    }
}

internal fun readingText(source: String, query: String?, highlight: SpanStyle): AnnotatedString {
    val needle = query?.trim()?.takeIf { it.isNotEmpty() }
    val rendered = buildAnnotatedString {
        var cursor = 0
        for (match in inlineMarkup.findAll(source)) {
            appendProse(source.substring(cursor, match.range.first))
            val code = match.groups[1]?.value
            if (code != null) {
                withStyle(inlineCode) { append(code) }
            } else {
                withStyle(strong) { appendProse(match.groupValues[2]) }
            }
            cursor = match.range.last + 1
        }
        appendProse(source.substring(cursor))
    }
    if (needle == null) return rendered
    // A search for literal Markdown delimiters must still reveal its match.
    val display = if (source.contains(needle, ignoreCase = true) && !rendered.text.contains(needle, ignoreCase = true)) {
        AnnotatedString(source)
    } else rendered
    return buildAnnotatedString {
        append(display)
        var index = display.text.indexOf(needle, ignoreCase = true)
        while (index >= 0) {
            addStyle(highlight, index, index + needle.length)
            index = display.text.indexOf(needle, index + needle.length, ignoreCase = true)
        }
    }
}
