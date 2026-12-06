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
        // A longer run of code before: only its last stretch is kept — a name at its start whole.
        val far = KotlinStringLiterals.scan(Path.of("Example.kt"), "val a = \"one\"\n".repeat(8) + "Button(onClick = onClick) {\n    Text(\"Send\")").last().before
        assertTrue(far.endsWith("Button(onClick = onClick) {\n    Text(") && far.length <= KotlinStringLiteral.BEFORE + 3, "only its last stretch, with what hands the literal over at the end: <$far>")
        // …and a name at its start is kept whole, so that its remainder cannot read as a shorter one.
        val name = "n".repeat(70)
        val named = KotlinStringLiterals.scan(Path.of("Example.kt"), "val a = 1\nval $name = \"token\"\n").last()
        assertEquals("$name =", named.before)
        assertEquals(name, named.argument)
        assertTrue(found[0].saysSomething)
        assertFalse(KotlinStringLiteral(Path.of("x"), 1, "·", false, "·", "").saysSomething, "a mark is not a word")
        assertFalse(KotlinStringLiteral(Path.of("x"), 1, "${'$'}count", false, "$template", "").saysSomething, "a template alone says nothing of its own")
    }

    @Test
    fun `says which call a literal stands in, at which place, and under what name`() {
        // Read off the file's brackets as the file is read — strings and comments skipped — so that
        // a bracket inside an earlier argument's string is not counted, and a call inside another
        // call's argument is the one the literal is in.
        val source = "Text(\"Send\")\n" +
            "Text(\n" +
            "    modifier = Modifier.testTag(\"(\"),\n" +
            "    text = \"Send\",\n" +
            ")\n" +
            "Toast.makeText(context, \"Signed out\", Toast.LENGTH_SHORT)\n" +
            "val key = \"connId\"\n" +
            "Box { text = \"Send\" }\n" +
            "cm.setPrimaryClip(ClipData.newPlainText(\"code\", code))\n" +
            "list.joinToString(\", \")\n" +
            "fun Label(text: String = \"\") {}\n" +
            "Label(nested = listOf(1), text = \"Send\")\n"
        val found = KotlinStringLiterals.scan(Path.of("Example.kt"), source)
        assertEquals(listOf("Send", "(", "Send", "Signed out", "connId", "Send", "code", ", ", "", "Send"), found.map { it.text })
        assertEquals(listOf("Text", "Modifier.testTag", "Text", "Toast.makeText", null, null, "ClipData.newPlainText", "list.joinToString", null, "Label"), found.map { it.call })
        assertEquals(listOf(0, 0, 1, 1, -1, -1, 0, 0, -1, 1), found.map { it.index })
        assertEquals(listOf(null, null, "text", null, "key", "text", null, null, null, "text"), found.map { it.argument })
        // A string with brackets of its own before the literal, and a comment with a call in it:
        // neither moves the literal out of its call.
        val noisy = KotlinStringLiterals.scan(Path.of("Example.kt"), "Text(\n    // (Text( \"not this one\"\n    text = \"Send\",\n)\n").last()
        assertEquals("Text", noisy.call)
        assertEquals(0, noisy.index)
        assertEquals("text", noisy.argument)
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
