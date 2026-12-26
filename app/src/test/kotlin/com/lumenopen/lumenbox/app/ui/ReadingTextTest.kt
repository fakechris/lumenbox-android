package com.lumenopen.lumenbox.app.ui

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReadingTextTest {
    private val highlight = SpanStyle(fontWeight = FontWeight.Bold)

    @Test
    fun tracksOnlyUnspacedBoundariesWithoutInsertingCharacters() {
        val source = "解决了LumenBox在 Android 和 iOS 上的30秒，1.8 s。"
        val text = readingText(source, null, highlight)
        assertEquals(source, text.text)
        assertEquals(listOf("了", "在", "的", "秒"), text.spanStyles.map { source.substring(it.start, it.end) })
    }

    @Test
    fun stylesInlineCodeAndEmphasisWithoutShiftingSearchMatches() {
        val text = readingText("**恢复连接**：`同步A.json`，同步A", "同步a", highlight)
        assertEquals("恢复连接：同步A.json，同步A", text.text)
        val spans = text.spanStyles
        assertEquals("恢复连接", spans.single { it.item.fontWeight == FontWeight.SemiBold }.let { text.text.substring(it.start, it.end) })
        val code = spans.single { it.item.fontFamily == FontFamily.Monospace }
        assertEquals("同步A.json", text.text.substring(code.start, code.end))
        assertEquals(0.9.em, code.item.fontSize)
        assertEquals(1, spans.count { it.item.letterSpacing == 0.14.em })
        assertEquals(listOf("同步A", "同步A"), spans.filter { it.item == highlight }.map { text.text.substring(it.start, it.end) })
    }

    @Test
    fun keepsUnclosedAndEscapedMarkupAndCanRevealLiteralSearches() {
        for (source in listOf("**Pending", "`sync-report", "\\**escaped**", "2 ** 3 ** 4", "``code``")) {
            assertEquals(source, readingText(source, null, highlight).text)
        }
        val source = "**Synced**"
        val text = readingText(source, "**", highlight)
        assertEquals(source, text.text)
        assertEquals(2, text.spanStyles.count { it.item == highlight })
    }
}
