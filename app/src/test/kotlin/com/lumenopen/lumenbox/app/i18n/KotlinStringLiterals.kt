package com.lumenopen.lumenbox.app.i18n

import java.nio.file.Path

/**
 * A string literal as a Kotlin file writes it (`INV-2764`).
 *
 * @property text what stands between the quotes, templates left as written.
 * @property static the same with every template (`$name`, `${…}`) taken out and a [TEMPLATE] left in its place:
 * what the person reads when nothing is filled in.
 */
data class KotlinStringLiteral(
    val file: Path,
    val line: Int,
    val text: String,
    val raw: Boolean,
    val static: String,
    /** The code right before the opening quote, its trailing spaces and line breaks let go of. */
    val before: String,
) {
    /** Whether a person could read a word of it: a letter or a digit outside the templates. */
    val saysSomething: Boolean
        get() = static.any { it != TEMPLATE && (it.isLetterOrDigit()) }

    /** Where it is, for a message: the path from the module and its line. */
    fun where(root: Path): String = "${root.relativize(file)}:${line}"

    companion object {
        /** The mark a template leaves in [static]. */
        const val TEMPLATE = '\u0000'
    }
}

/**
 * Reads the string literals of a Kotlin file the way the compiler does: past comments and character literals,
 * through escapes, in and out of the templates inside strings — a literal inside `${ … }` is a literal too.
 */
object KotlinStringLiterals {
    fun scan(file: Path, source: String): List<KotlinStringLiteral> {
        val found = ArrayList<KotlinStringLiteral>()
        scanCode(file, source, 0, inTemplate = false, found)
        return found
    }

    /** Scans code from [from]; in a template, stops after its closing brace. Says where it stopped. */
    private fun scanCode(file: Path, src: String, from: Int, inTemplate: Boolean, found: MutableList<KotlinStringLiteral>): Int {
        var i = from
        var depth = 0
        while (i < src.length) {
            when {
                src.startsWith("//", i) -> while (i < src.length && src[i] != '\n') i++
                src.startsWith("/*", i) -> {
                    var open = 1
                    i += 2
                    while (i < src.length && open > 0) {
                        when {
                            src.startsWith("/*", i) -> { open++; i += 2 }
                            src.startsWith("*/", i) -> { open--; i += 2 }
                            else -> i++
                        }
                    }
                }
                src[i] == '"' -> i = scanString(file, src, i, found)
                src[i] == '\'' -> i = afterCharLiteral(src, i)
                inTemplate && src[i] == '{' -> { depth++; i++ }
                inTemplate && src[i] == '}' -> if (depth == 0) return i + 1 else { depth--; i++ }
                else -> i++
            }
        }
        return i
    }

    private fun scanString(file: Path, src: String, start: Int, found: MutableList<KotlinStringLiteral>): Int {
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
                    i = scanCode(file, src, i + 2, inTemplate = true, found).coerceAtMost(end)
                }
                c == '$' && i + 1 < end && src[i + 1].isJavaIdentifierStart() -> {
                    static.append(KotlinStringLiteral.TEMPLATE)
                    i += 2
                    while (i < end && src[i].isJavaIdentifierPart()) i++
                }
                else -> { static.append(c); i++ }
            }
        }
        found += KotlinStringLiteral(
            file = file,
            line = src.substring(0, start).count { it == '\n' } + 1,
            text = src.substring(contentStart, end),
            raw = raw,
            static = static.toString(),
            before = src.substring((start - BEFORE).coerceAtLeast(0), start).trimEnd(),
        )
        return if (raw && end < src.length) end + 3 else if (!raw && end < src.length && src[end] == '"') end + 1 else end
    }

    /** How much of the code before a literal is kept: a long call's arguments, and what opened them. */
    private const val BEFORE = 400

    /** A character literal: one character, or an escape of one — `'\n'`, `'\''`, `'\u0041'` — between quotes. */
    private val CHAR_LITERAL = Regex("""'(?:[^'\\\n]|\\[^\n]|\\u[0-9a-fA-F]{4})'""")

    /** After a character literal. A stray quote stands for itself. */
    private fun afterCharLiteral(src: String, start: Int): Int =
        CHAR_LITERAL.matchAt(src, start)?.range?.last?.plus(1) ?: start + 1
}
