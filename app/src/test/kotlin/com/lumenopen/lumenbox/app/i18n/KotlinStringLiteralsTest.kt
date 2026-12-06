package com.lumenopen.lumenbox.app.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/** That the reader of Kotlin literals sees what the compiler sees — the gate over hard-coded sentences stands on it. */
class KotlinStringLiteralsTest {
    private val template = KotlinStringLiteral.TEMPLATE

    @Test
    fun `reads literals past comments, escapes, character literals and nested templates`() {
        val source = "// \"commented out\"\n" +
            "/* \"block ${'$'}x\" */\n" +
            "val a = \"plain\"\n" +
            "val b = \"quote \\\" and newline \\n and a dollar \\${'$'}\"\n" +
            "val c = \"count: ${'$'}{list.joinToString { \", \" }}\"\n" +
            "val d = \"${'$'}name is here\"\n" +
            "val e = \"\"\"raw \"with\" quotes ${'$'}{1 + 1}\"\"\"\n" +
            "val f = 'x'\n" +
            "val g = \"中文句子\"\n" +
            "Text(\"Settings\")\n"
        val found = KotlinStringLiterals.scan(Path.of("Example.kt"), source)

        assertEquals(
            listOf("plain", "quote \\\" and newline \\n and a dollar \\${'$'}", ", ", "count: ${'$'}{list.joinToString { \", \" }}", "${'$'}name is here", "raw \"with\" quotes ${'$'}{1 + 1}", "中文句子", "Settings"),
            found.map { it.text },
        )
        assertEquals(listOf(3, 4, 5, 5, 6, 7, 9, 10), found.map { it.line })
        assertEquals(listOf(false, false, false, false, false, true, false, false), found.map { it.raw })
        assertEquals("plain", found[0].static)
        assertEquals("count: $template", found[3].static)
        assertEquals("$template is here", found[4].static)
        assertEquals("raw \"with\" quotes $template", found[5].static)
        assertEquals(listOf(true, true, false, true, true, true, true, true), found.map { it.saysSomething })
    }

    @Test
    fun `says what stands right before the literal`() {
        val source = "Text(\"Settings\")\n  contentDescription = \"Close\"\nval title = \"unused\""
        // What stands right before each: the code up to the quote — only its last stretch, 60
        // characters at most — its trailing spaces let go of, so that what hands the literal over
        // is at the end.
        val found = KotlinStringLiterals.scan(Path.of("Example.kt"), source)
        assertEquals(listOf("Settings", "Close", "unused"), found.map { it.text })
        assertEquals("Text(", found[0].before)
        assertEquals("Text(\"Settings\")\n  contentDescription =", found[1].before)
        assertEquals("Text(\"Settings\")\n  contentDescription = \"Close\"\nval title =", found[2].before)
        val far = KotlinStringLiterals.scan(Path.of("Example.kt"), "val a = \"one\"\n".repeat(8) + "Button(onClick = onClick) {\n    Text(\"Send\")").last().before
        assertTrue(far.length <= 60 && far.endsWith("Button(onClick = onClick) {\n    Text("), "only its last stretch, with what hands the literal over at the end: <$far>")
        assertTrue(found[0].saysSomething)
        assertFalse(KotlinStringLiteral(Path.of("x"), 1, "·", false, "·", "").saysSomething, "a mark is not a word")
        assertFalse(KotlinStringLiteral(Path.of("x"), 1, "${'$'}count", false, "$template", "").saysSomething, "a template alone says nothing of its own")
    }

    @Test
    fun `an unterminated literal ends at its line`() {
        val found = KotlinStringLiterals.scan(Path.of("Example.kt"), "val a = \"open\nval b = 1")
        assertEquals(listOf("open"), found.map { it.text })
    }
}
