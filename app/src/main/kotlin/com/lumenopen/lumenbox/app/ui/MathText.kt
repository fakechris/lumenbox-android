package com.lumenopen.lumenbox.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import com.agog.mathdisplay.MTMathView
import com.agog.mathdisplay.parse.MTParseErrors

private fun typeset(context: Context, latex: String, display: Boolean, size: Float, color: Int): Bitmap? {
    // Untrusted transcripts: bound recursive layout and bitmap allocation.
    if (latex.any { it.code > 127 }) return null // AndroidMath silently drops unsupported glyphs.
    if (latex.count { it == '{' || it == '\\' || it == '^' || it == '_' } > 96) return null
    return try {
        val view = MTMathView(context.applicationContext).apply {
            // Italic glyphs can extend past the advance width.
            val inset = (size * 0.1f).toInt()
            setPadding(inset, inset, inset, inset)
            fontSize = size
            textColor = color
            if (!display) labelMode = MTMathView.MTMathViewMode.KMTMathViewModeText
            this.latex = latex
        }
        if (view.lastError.errorcode != MTParseErrors.ErrorNone) return null
        view.measure(0, 0)
        val w = view.measuredWidth
        val h = view.measuredHeight
        if (w !in 2..4096 || h !in 2..1024 || w * h > 1_000_000) return null
        view.layout(0, 0, w, h)
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    } catch (_: Exception) {
        null
    } catch (_: LinkageError) {
        null
    }
}

@Composable
internal fun MathText(text: AnnotatedString, style: TextStyle, modifier: Modifier = Modifier) {
    val ranges = text.getStringAnnotations(MATH_TAG, 0, text.length)
    if (ranges.isEmpty()) {
        Text(text, modifier, style = style)
        return
    }
    val density = LocalDensity.current
    val size = with(density) { style.fontSize.toPx() }
    val color = LocalContentColor.current.toArgb()
    val context = LocalContext.current
    var remainingPixels = 2_000_000
    val images = ranges.take(64).map { range ->
        val raw = text.text.substring(range.start, range.end)
        val latex = raw.drop(range.item.length).dropLast(range.item.length).trim()
        val display = range.item == "\\[" || range.item == "$$"
        if (remainingPixels <= 0) return@map null
        remember(raw, size, color) {
            typeset(context, latex, display, size, color)?.asImageBitmap()
        }?.also { remainingPixels -= it.width * it.height }
    }

    @Composable
    fun prose(start: Int, end: Int) {
        if (start >= end) return
        val inline = mutableMapOf<String, InlineTextContent>()
        val content = buildAnnotatedString {
            var cursor = start
            images.forEachIndexed { i, image ->
                val range = ranges[i]
                if (range.start < start || range.end > end) return@forEachIndexed
                if (image == null) return@forEachIndexed
                append(text, cursor, range.start)
                val key = i.toString()
                appendInlineContent(key, text.text.substring(range.start, range.end))
                val box = with(density) {
                    Placeholder(image.width.toSp(), image.height.toSp(), PlaceholderVerticalAlign.TextCenter)
                }
                inline[key] = InlineTextContent(box) { Image(image, contentDescription = null) }
                cursor = range.end
            }
            append(text, cursor, end)
        }
        Text(content, style = style, inlineContent = inline)
    }

    BoxWithConstraints(modifier) {
        val displays = images.indices.filter { index ->
            val image = images[index] ?: return@filter false
            val delimiter = ranges[index].item
            delimiter == "\\[" || delimiter == "$$" || image.width > constraints.maxWidth
        }
        if (displays.isEmpty()) {
            prose(0, text.length)
        } else {
            Column {
                var cursor = 0
                for (index in displays) {
                    val range = ranges[index]
                    val end = if (text.text.getOrNull(range.start - 1) == '\n') range.start - 1 else range.start
                    prose(cursor, end)
                    Image(
                        images[index]!!,
                        contentDescription = text.text.substring(range.start, range.end),
                        modifier = Modifier.padding(vertical = 6.dp).horizontalScroll(rememberScrollState()),
                    )
                    cursor = range.end + if (text.text.getOrNull(range.end) == '\n') 1 else 0
                }
                prose(cursor, text.length)
            }
        }
    }
}
