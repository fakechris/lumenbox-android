package com.lumenopen.lumenbox.app.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em

// Only complete, single-line spans. Keep incomplete streaming tokens visible.
private val inlineMarkup = Regex("""(?<![\\`])`([^`\n]+)`(?!`)|(?<![\\*])\*\*(?!\s)([^*`\n]+)(?<![\\\s])\*\*(?!\*)""")
internal val inlineCode = SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.9.em)
internal val strong = SpanStyle(fontWeight = FontWeight.SemiBold)
private val boundary = SpanStyle(letterSpacing = 0.14.em)

private fun Char.isLatinOrDigit() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
private fun Char.isHan() = this in '\u3400'..'\u4dbf' || this in '\u4e00'..'\u9fff'

// Track the Han glyph, not the identifier. No synthetic spaces in search or accessibility text.
internal fun AnnotatedString.Builder.appendProse(value: String, mark: SearchMark?) {
    val start = length
    append(value)
    mark?.highlight(this, value)
    for (i in value.indices) {
        if (!value[i].isHan()) continue
        if (value.getOrNull(i - 1)?.isLatinOrDigit() == true || value.getOrNull(i + 1)?.isLatinOrDigit() == true) {
            addStyle(boundary, start + i, start + i + 1)
        }
    }
}

internal fun readingText(source: String, mark: SearchMark?): AnnotatedString {
    // Search runs against the source. Reveal delimiters when asked for them; otherwise
    // search each run separately so removing markup never creates a new match.
    if (mark != null && ('*' in mark.needle || '`' in mark.needle) && source.contains(mark.needle, ignoreCase = true)) {
        return mark.plainText(source)
    }
    return buildAnnotatedString {
        var cursor = 0
        for (match in inlineMarkup.findAll(source)) {
            appendProse(source.substring(cursor, match.range.first), mark)
            val code = match.groups[1]?.value
            if (code != null) {
                withStyle(inlineCode) { append(code) }
                mark?.highlight(this, code)
            } else {
                withStyle(strong) { appendProse(match.groupValues[2], mark) }
            }
            cursor = match.range.last + 1
        }
        appendProse(source.substring(cursor), mark)
    }
}

internal data class SearchMark(val needle: String, val style: SpanStyle) {
    init {
        require(needle.isNotBlank())
    }

    fun highlight(builder: AnnotatedString.Builder, appended: String) {
        val offset = builder.length - appended.length
        var index = appended.indexOf(needle, ignoreCase = true)
        while (index >= 0) {
            builder.addStyle(style, offset + index, offset + index + needle.length)
            index = appended.indexOf(needle, index + needle.length, ignoreCase = true)
        }
    }

    fun applyTo(rendered: AnnotatedString) = buildAnnotatedString {
        append(rendered)
        highlight(this, rendered.text)
    }
}

internal fun SearchMark?.plainText(text: String): AnnotatedString {
    val rendered = AnnotatedString(text)
    return this?.applyTo(rendered) ?: rendered
}
