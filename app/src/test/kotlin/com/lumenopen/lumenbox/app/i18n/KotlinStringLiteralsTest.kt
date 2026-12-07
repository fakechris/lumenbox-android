package com.lumenopen.lumenbox.app.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/** That the reader of Kotlin literals sees what the compiler sees — the gate over hard-coded sentences stands on it. */
class KotlinStringLiteralsTest {
    private val template = KotlinStringLiteral.TEMPLATE

    /** The literals of the body of a function, as the gate reads it over a file. */
    private fun scan(body: String): List<KotlinStringLiteral> = KotlinStringLiterals.scan(Path.of("Example.kt"), "fun example() {\n$body\n}\n")

    /** A call, the place in it, and the name under which the literal stands: one triple for each literal. */
    private fun places(code: String): List<Triple<String?, Int, String?>> = scan(code).map { Triple(it.call, it.index, it.argument) }

    @Test
    fun `reads literals past comments, escapes, character literals and nested templates`() {
        val found = scan("// \"commented out\"\n" +
            "/* \"block ${'$'}x\" */\n" +
            "val a = \"plain\"\n" +
            "val b = \"quote \\\" and newline \\n and a dollar \\${'$'}\"\n" +
            "val c = \"count: ${'$'}{list.joinToString { \", \" }}\"\n" +
            "val d = \"${'$'}name is here\"\n" +
            "val e = \"\"\"raw \"with\" quotes ${'$'}{1 + 1}\"\"\"\n" +
            "val f = 'x'\n" +
            "val g = \"中文句子\"\n" +
            "Text(\"Settings\")")

        assertEquals(
            listOf("plain", "quote \\\" and newline \\n and a dollar \\${'$'}", ", ", "count: ${'$'}{list.joinToString { \", \" }}", "${'$'}name is here", "raw \"with\" quotes ${'$'}{1 + 1}", "中文句子", "Settings"),
            found.map { it.text },
        )
        assertEquals(listOf(4, 5, 6, 6, 7, 8, 10, 11), found.map { it.line })
        assertEquals(listOf(false, false, false, false, false, true, false, false), found.map { it.raw })
        assertEquals("plain", found[0].static)
        assertEquals("quote \" and newline \n and a dollar ${'$'}", found[1].static)
        assertEquals("count: $template", found[3].static)
        assertEquals("$template is here", found[4].static)
        assertEquals("raw \"with\" quotes $template", found[5].static)
        assertEquals(listOf(true, true, false, true, true, true, true, true), found.map { it.saysSomething })
    }

    @Test
    fun `escapes are read as the compiler reads them`() {
        // As written between the quotes, and as read: a Chinese character written as an escape is Chinese.
        val found = scan("""val a = "\u4e2d\u6587 \n\t\\ \" \$ "
    Text("\u53d1\u9001")
    val b = "\u0020"""")
        assertEquals(listOf("""\u4e2d\u6587 \n\t\\ \" \$ """, """\u53d1\u9001""", """\u0020"""), found.map { it.text })
        assertEquals("中文 \n\t\\ \" \$ ", found[0].static)
        assertEquals("发送", found[1].static)
        assertTrue(shownToAPerson(found[1]), "a sentence written in escapes is not hidden from the gate")
        assertFalse(found[2].saysSomething, "an escaped space is a space")    }

    @Test
    fun `says which call a literal stands in, at which place, and under what name`() {
        // Read off the tree the compiler builds, so that a bracket inside an earlier argument's string
        // is not counted, and a call inside another call's argument is the one the literal is in.
        val found = scan("Text(\"Send\")\n" +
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
            "Label(nested = listOf(1), text = \"Send\")\n")
        assertEquals(listOf("Send", "(", "Send", "Signed out", "connId", "Send", "code", ", ", "", "Send"), found.map { it.text })
        assertEquals(listOf("Text", "Modifier.testTag", "Text", "Toast.makeText", null, null, "ClipData.newPlainText", "list.joinToString", null, "Label"), found.map { it.call })
        assertEquals(listOf(0, 0, 1, 1, -1, -1, 0, 0, -1, 1), found.map { it.index })
        assertEquals(listOf(null, null, "text", null, "key", "text", null, null, null, "text"), found.map { it.argument })
        assertEquals(listOf(true, false, true, true, false, false, false, false, false, false), found.map(::shownToAPerson))
    }

    @Test
    fun `a wrapper does not hide where a literal stands, and a boundary does not lend it a call`() {
        // Wrappers, passed through: parentheses, a comment, a branch of an `if` or a `when`, an `?:`, a `+`.
        assertEquals(listOf(Triple("Text", 0, "text")), places("Text(text = (\"Send\"))"))
        assertEquals(listOf(Triple("Text", 0, null)), places("Text /* the title */ (\"Send\")"))
        assertEquals(listOf(Triple("Text", 0, "text")), places("Text(\n    text = /* the sentence */ \"Send\",\n)"))
        assertEquals(
            listOf(Triple("Icon", 0, "contentDescription"), Triple("Icon", 0, "contentDescription")),
            places("Icon(contentDescription = if (open) \"Open\" else \"Close\")"),
        )
        assertEquals(listOf(Triple("Text", 0, "text")), places("Text(text = title ?: \"Send\")"))
        assertEquals(
            listOf(Triple("Text", 1, "text"), Triple("Text", 1, "text")),
            places("Text(modifier = Modifier, text = when (state) { 1 -> \"One\" else -> \"Other\" })"),
        )
        // Boundaries: an index, a lambda, another string's template.
        assertEquals(listOf(Triple(null, -1, null)), places("Text(text = labels[\"status_key\"])"))
        assertEquals(listOf(Triple(null, -1, null), Triple(null, -1, null)), places("labels[\"status_key\"] = \"Status\""))
        assertEquals(listOf(Triple(null, -1, null)), places("Text(text = remember { \"Send\" })"))
        assertEquals(listOf(Triple(null, -1, null), Triple("Text", 0, "text")), places("Text(text = \"${'$'}{labels[\"status_key\"]}\")"))
        // A string that is itself the template's expression is what the outer string says.
        assertEquals(listOf(Triple("Text", 0, "text"), Triple("Text", 0, "text")), places("Text(text = \"${'$'}{\"Send\"}\")"))
        // A name it is assigned to, wherever it stands.
        assertEquals(listOf(Triple(null, -1, "text")), places("text = \"Send\""))
        // What turns the words into something else is not passed through: a comparison answers yes or
        // no, so the word it looks at is not what the screen is given — inside a template or bare.
        assertEquals(listOf(Triple(null, -1, null), Triple("Text", 0, "text")), places("Text(text = \"${'$'}{kind == \"assistant\"}\")"))
        assertEquals(listOf(Triple(null, -1, null), Triple("Text", 0, "text")), places("Text(text = \"${'$'}{open && kind == \"assistant\"} · ${'$'}{count}\")"))
        assertEquals(listOf(Triple(null, -1, null)), places("Text(text = title == \"Send\")"))
    }

    @Test
    fun `the escapes inside a character literal do not end it early`() {
        // An escaped quote, a newline, a unicode escape and a backslash: each is one character, and
        // the literal after it is still a literal.
        val found = scan("val apostrophe = '\\''; Text(\"'Save'\")\n" +
            "val newline = '\\n'; Text(\"Close\")\n" +
            "val letter = '\\u0041'; Text(\"中\")\n" +
            "val backslash = '\\\\'; Text(\"Back\")")
        assertEquals(listOf("'Save'", "Close", "中", "Back"), found.map { it.text })
    }

    @Test
    fun `a raw string is read to its closing quotes, past the strings inside its templates`() {
        val dollar = '$'
        // A raw string inside a template of a raw string: its quotes close it, not the outer string.
        // At the end, six quotes are an empty string and seven a string of one quote.
        val quotes = "\""
        val found = scan("Text(\"\"\"${dollar}{\"\"\"token\"\"\"}Send\"\"\")\n" +
            "val four = \"\"\"\"a\"\"\"\"\n" +
            "val six = ${quotes.repeat(6)}\n" +
            "val seven = ${quotes.repeat(7)}\n")
        // The string inside the template is read while the outer one is: it comes first.
        assertEquals(listOf("token", "${dollar}{\"\"\"token\"\"\"}Send", "\"a\"", "", "\""), found.map { it.text })
        assertEquals(listOf(true, true, true, true, true), found.map { it.raw })
        val outer = found[1]
        assertEquals("$template" + "Send", outer.static)
        assertEquals("Text", outer.call)
        // What the person reads — `tokenSend` — is the outer literal's, handed to Compose's `Text(…)`, and the
        // word inside its template is read as it is: it has the outer literal's place.
        assertTrue(shownToAPerson(outer), "the sentence inside the template's string is not hidden from the gate")
        assertEquals("Text", found[0].call)
        assertTrue(shownToAPerson(found[0]), "a word inside a shown string's template is shown too")
    }

    @Test
    fun `an unterminated literal ends at its line`() {
        val found = scan("val a = \"open\nval b = 1")
        assertEquals(listOf("open"), found.map { it.text })
        assertEquals("open", found[0].static)
    }

    @Test
    fun `where a literal is, for a message`() {
        val found = scan("val a = 1\n    Text(\"Send\")")
        val literal = found.single().let { it.copy(file = Path.of("app/Example.kt")) }
        assertEquals(3, literal.line)
        assertEquals("Example.kt:3", literal.where(Path.of("app")))
    }
}
