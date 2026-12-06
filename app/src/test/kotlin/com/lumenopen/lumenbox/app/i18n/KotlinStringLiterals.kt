package com.lumenopen.lumenbox.app.i18n

import java.nio.file.Path

/**
 * A string literal as a Kotlin file writes it (`INV-2764`).
 *
 * @property text what stands between the quotes, templates left as written.
 * @property static the same with every template (`$name`, `${…}`) taken out and a [TEMPLATE] left in its place:
 * what the person reads when nothing is filled in.
 * @property before the code right before the opening quote: its last stretch — [BEFORE] characters at
 * most, a name at its start kept whole — and its trailing spaces let go of.
 * @property call where the literal stands as an argument: the call whose parentheses it is in directly, as
 * written — `Text`, `Toast.makeText`, `ClipData.newPlainText`. Null in a block, in a template, bare, and in
 * a declaration's default (`text: String = "…"`), which is no call. Read off the file's own brackets as the
 * file is read, so a bracket inside an earlier argument's string does not count.
 * @property index in a call: how many arguments were given before it, named or not; -1 elsewhere.
 * @property argument the name given or assigned right before it — the `text` of `text = "…"` — null where
 * it stands bare, and in a declaration's default, whose name before the `=` is its type.
 */
data class KotlinStringLiteral(
    val file: Path,
    val line: Int,
    val text: String,
    val raw: Boolean,
    val static: String,
    val before: String,
    val call: String? = null,
    val index: Int = -1,
    val argument: String? = null,
) {
    /** Whether a person could read a word of it: a letter or a digit outside the templates. */
    val saysSomething: Boolean
        get() = static.any { it != TEMPLATE && (it.isLetterOrDigit()) }

    /** Where it is, for a message: the path from the module and its line. */
    fun where(root: Path): String = "${root.relativize(file)}:${line}"

    companion object {
        /** The mark a template leaves in [static]. */
        const val TEMPLATE = '\u0000'

        /** How much of the code before a literal is kept. */
        const val BEFORE = 60
    }
}

/**
 * Reads the string literals of a Kotlin file the way the compiler does: past comments and character literals,
 * through escapes, in and out of the templates inside strings — a literal inside `${ … }` is a literal too.
 * The brackets read on the way say where each literal stands.
 */
object KotlinStringLiterals {
    fun scan(file: Path, source: String): List<KotlinStringLiteral> = Reading(file, source).scan()
}

private class Reading(private val file: Path, private val src: String) {
    /** A bracket still open: a call's parenthesis with the call's name, a block's brace, or a template's brace, which ends where its expression does. */
    private class Open(val kind: Char, val name: String?, val template: Boolean = false) {
        var commas = 0
    }

    private val open = ArrayList<Open>()
    private val found = ArrayList<KotlinStringLiteral>()

    fun scan(): List<KotlinStringLiteral> {
        code(0, inTemplate = false)
        return found
    }

    /** Scans code from [from]; in a template, stops after its closing brace. Says where it stopped. */
    private fun code(from: Int, inTemplate: Boolean): Int {
        var i = from
        while (i < src.length) {
            when {
                src.startsWith("//", i) -> while (i < src.length && src[i] != '\n') i++
                src.startsWith("/*", i) -> {
                    var nested = 1
                    i += 2
                    while (i < src.length && nested > 0) {
                        when {
                            src.startsWith("/*", i) -> { nested++; i += 2 }
                            src.startsWith("*/", i) -> { nested--; i += 2 }
                            else -> i++
                        }
                    }
                }
                src[i] == '"' -> i = string(i)
                src[i] == '\'' -> i = afterCharLiteral(src, i)
                src[i] == '(' -> { open += Open('(', callName(i)); i++ }
                src[i] == ')' -> { close('('); i++ }
                src[i] == '{' -> { open += Open('{', null); i++ }
                src[i] == '}' -> if (inTemplate && open.lastOrNull()?.template == true) {
                    open.removeAt(open.lastIndex)
                    return i + 1
                } else {
                    close('{'); i++
                }
                src[i] == ',' -> {
                    if (open.lastOrNull()?.kind == '(') open[open.lastIndex].commas++
                    i++
                }
                else -> i++
            }
        }
        return i
    }

    private fun close(kind: Char) {
        if (open.lastOrNull()?.kind == kind) open.removeAt(open.lastIndex)
    }

    /** The call whose parenthesis opens at [at]: its name as written, `Text` or `Toast.makeText`. Null where no name stands before it. */
    private fun callName(at: Int): String? {
        var i = at - 1
        while (i >= 0 && src[i].isWhitespace()) i--
        // Type arguments first: `listOf<String>(`.
        if (i >= 0 && src[i] == '>') {
            var depth = 0
            while (i >= 0) {
                if (src[i] == '>') depth++
                if (src[i] == '<') {
                    depth--
                    if (depth == 0) { i--; break }
                }
                i--
            }
            while (i >= 0 && src[i].isWhitespace()) i--
        }
        val end = i
        while (i >= 0 && src[i].isJavaIdentifierPart()) i--
        if (i == end) return null
        var name = src.substring(i + 1, end + 1)
        // A dotted name, name by name: `Toast.makeText`, `ClipData.newPlainText`.
        while (i >= 2 && src[i] == '.' && src[i - 1].isJavaIdentifierPart()) {
            var start = i - 1
            while (start >= 0 && src[start].isJavaIdentifierPart()) start--
            name = src.substring(start + 1, i) + "." + name
            i = start
        }
        return name
    }

    private fun string(start: Int): Int {
        val raw = src.startsWith("\"\"\"", start)
        val contentStart = if (raw) start + 3 else start + 1
        var end = src.length
        val static = StringBuilder()
        var i = contentStart
        while (i < end) {
            val c = src[i]
            when {
                // A raw string closes on three quotes that end their run: a fourth is a quote inside it.
                // Read forward, past the templates — a string inside one may hold three quotes of its own.
                raw && src.startsWith("\"\"\"", i) && !src.startsWith("\"", i + 3) -> end = i
                !raw && c == '\\' && i + 1 < end -> { static.append(src, i, i + 2); i += 2 }
                !raw && (c == '"' || c == '\n') -> end = i
                c == '$' && i + 1 < end && src[i + 1] == '{' -> {
                    static.append(KotlinStringLiteral.TEMPLATE)
                    open += Open('{', null, template = true)
                    i = code(i + 2, inTemplate = true).coerceAtMost(end)
                    // A template that never closed: its brace is not left open over the rest of the file.
                    if (open.lastOrNull()?.template == true) open.removeAt(open.lastIndex)
                }
                c == '$' && i + 1 < end && src[i + 1].isJavaIdentifierStart() -> {
                    static.append(KotlinStringLiteral.TEMPLATE)
                    i += 2
                    while (i < end && src[i].isJavaIdentifierPart()) i++
                }
                else -> { static.append(c); i++ }
            }
        }
        // What stands right before: the last stretch of the code — a name at its start kept whole,
        // so that its remainder cannot read as a shorter name.
        var from = (start - KotlinStringLiteral.BEFORE).coerceAtLeast(0)
        while (from > 0 && src[from - 1].isJavaIdentifierPart()) from--
        val before = src.substring(from, start).trimEnd()
        // The name it is given or assigned under — unless that is a declaration's default (`text: String =`),
        // where what stands before the name is its type.
        val given = ASSIGNED_TO.find(before)
        val declared = given != null && before.substring(0, given.range.first).trimEnd().endsWith(":")
        val innermost = open.lastOrNull()?.takeIf { it.kind == '(' && !declared }
        found += KotlinStringLiteral(
            file = file,
            line = src.substring(0, start).count { it == '\n' } + 1,
            text = src.substring(contentStart, end),
            raw = raw,
            static = static.toString(),
            before = before,
            call = innermost?.name,
            index = innermost?.commas ?: -1,
            argument = if (declared) null else given?.groupValues?.get(1),
        )
        return if (raw && end < src.length) end + 3 else if (!raw && end < src.length && src[end] == '"') end + 1 else end
    }

    companion object {
        /** A name given or assigned to, right before the literal: `text =`. Not `==`, `>=`, `+=`: no name ends in their mark. */
        private val ASSIGNED_TO = Regex("""([A-Za-z_][A-Za-z0-9_]*)\s*=$""")

        /** A character literal: one character, or an escape of one — `'\n'`, `'\''`, `'\u0041'` — between quotes. */
        private val CHAR_LITERAL = Regex("""'(?:[^'\\\n]|\\[^\n]|\\u[0-9a-fA-F]{4})'""")

        /** After a character literal. A stray quote stands for itself. */
        private fun afterCharLiteral(src: String, start: Int): Int =
            CHAR_LITERAL.matchAt(src, start)?.range?.last?.plus(1) ?: start + 1
    }
}
