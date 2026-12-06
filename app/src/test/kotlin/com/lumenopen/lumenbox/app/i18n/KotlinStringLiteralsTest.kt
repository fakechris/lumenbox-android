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
        // What stands right before each: the code up to the quote — only its last stretch, 400
        // characters at most, a long call's arguments and what opened them — its trailing spaces
        // let go of, so that what hands the literal over is at the end.
        val found = KotlinStringLiterals.scan(Path.of("Example.kt"), source)
        assertEquals(listOf("Settings", "Close", "unused"), found.map { it.text })
        assertEquals("Text(", found[0].before)
        assertEquals("Text(\"Settings\")\n  contentDescription =", found[1].before)
        assertEquals("Text(\"Settings\")\n  contentDescription = \"Close\"\nval title =", found[2].before)
        val far = KotlinStringLiterals.scan(Path.of("Example.kt"), "val a = \"one\"\n".repeat(8) + "Button(onClick = onClick) {\n    Text(\"Send\")").last().before
        assertTrue(far.length <= 400 && far.endsWith("Button(onClick = onClick) {\n    Text("), "only its last stretch, with what hands the literal over at the end: <$far>")
        // A long call: the call's name is still there, further back than a short stretch would keep.
        val head = "Text(\n" +
            "        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),\n" +
            "        color = MaterialTheme.colorScheme.onBackground,\n" +
            "        style = MaterialTheme.typography.bodyMedium,\n" +
            "        text = "
        val named = KotlinStringLiterals.scan(Path.of("Example.kt"), head + "\"Send\")\n)").single()
        assertEquals(head.trimEnd(), named.before)
        assertTrue(shownToAPerson(named), "Compose's `Text(…)`, its text named after other arguments")
        assertTrue(found[0].saysSomething)
        assertFalse(KotlinStringLiteral(Path.of("x"), 1, "·", false, "·", "").saysSomething, "a mark is not a word")
        assertFalse(KotlinStringLiteral(Path.of("x"), 1, "${'$'}count", false, "$template", "").saysSomething, "a template alone says nothing of its own")
    }

    @Test
    fun `the escapes inside a character literal do not end it early`() {
        // An escaped quote, a newline, a unicode escape and a backslash: each is one character, and
        // the literal ends at its own closing quote — not at the quote inside it, nor at the one after.
        val source = "val apostrophe = '\\'';Text(\"'Save'\")\n" +
            "val newline = '\\n';Text(\"Close\")\n" +
            "val letter = '\\u0041';Text(\"中\")\n" +
            "val backslash = '\\\\';Text(\"Back\")"
        val found = KotlinStringLiterals.scan(Path.of("Example.kt"), source)
        assertEquals(listOf("'Save'", "Close", "中", "Back"), found.map { it.text })
        assertEquals(listOf("Text(", "Text(", "Text(", "Text("), found.map { it.before.substringAfterLast(';') })
    }

    @Test
    fun `a raw string is read to its closing quotes, past the strings inside its templates`() {
        val dollar = '$'
        // A raw string inside a template of a raw string: its quotes close it, not the outer string.
        // At the end, six quotes are an empty string and seven a string of one quote.
        val quotes = "\""
        val source = "Text(\"\"\"${dollar}{\"\"\"token\"\"\"}Send\"\"\")\n" +
            "val four = \"\"\"\"a\"\"\"\"\n" +
            "val six = ${quotes.repeat(6)}\n" +
            "val seven = ${quotes.repeat(7)}\n"
        val found = KotlinStringLiterals.scan(Path.of("Example.kt"), source)
        // The string inside the template is read while the outer one is: it comes first.
        assertEquals(listOf("token", "${dollar}{\"\"\"token\"\"\"}Send", "\"a\"", "", "\""), found.map { it.text })
        assertEquals(listOf(true, true, true, true, true), found.map { it.raw })
        val outer = found[1]
        assertEquals("$template" + "Send", outer.static)
        assertEquals("Text(", outer.before)
        // What the person reads — `Send` — is the outer literal's, handed to Compose's `Text(…)`.
        assertTrue(shownToAPerson(outer), "the sentence inside the template's string is not hidden from the gate")
        assertFalse(shownToAPerson(found[0]), "a word inside the template is filled in, not read as it is")
    }

    @Test
    fun `an unterminated literal ends at its line`() {
        val found = KotlinStringLiterals.scan(Path.of("Example.kt"), "val a = \"open\nval b = 1")
        assertEquals(listOf("open"), found.map { it.text })
    }
}
