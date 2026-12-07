package com.lumenopen.lumenbox.app.i18n

import org.jetbrains.kotlin.lexer.KotlinLexer
import org.jetbrains.kotlin.lexer.KtTokens
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * A time, a size or a count reads the way this phone writes it (`INV-2764`): the app's code names no locale
 * and no pattern for what a person reads. It asks the system (`ui/LocalFormats.kt`), and the system answers
 * in the app's language. A locale or a pattern named in the code is how one place's way of writing becomes
 * everyone's.
 */
class LocalizedFormatsTest {
    private val app: Path = RepoRoot.path.resolve("app/src/main/kotlin")
    private val namedLocale = Regex("""\bLocale \. [A-Z][A-Z_]+\b""")
    private val namedPattern = Regex("""\b(ofPattern|SimpleDateFormat|forLanguageTag) \(""")

    /** The words of the code with the dots and the opening parentheses between them: no comment, nothing said in a string. */
    private fun code(source: String): String {
        val lexer = KotlinLexer()
        lexer.start(source)
        val words = ArrayList<String>()
        while (lexer.tokenType != null) {
            if (lexer.tokenType == KtTokens.IDENTIFIER || lexer.tokenType == KtTokens.DOT || lexer.tokenType == KtTokens.LPAR) words += lexer.tokenText
            lexer.advance()
        }
        return words.joinToString(" ")
    }

    @Test
    fun `the app's code names no locale and no pattern for what a person reads`() {
        val said = filesUnder(app, ".kt").flatMap { file ->
            val code = code(readText(file))
            (namedLocale.findAll(code).map { it.value } + namedPattern.findAll(code).map { it.value })
                .map { "${RepoRoot.path.relativize(file)}: $it" }
        }
        assertTrue(said.isEmpty()) {
            "a moment, a size or a count written the way one place writes it instead of this phone — ask the system (ui/LocalFormats.kt):\n${said.joinToString("\n")}"
        }
    }

    @Test
    fun `a locale or a pattern is seen in the code, and not in a comment or a string`() {
        val dollar = '$'
        assertEquals(
            listOf("Locale . US", "ofPattern ("),
            named("val size = String.format(Locale.US, \"${dollar}%.1f MB\")\nval date = DateTimeFormatter.ofPattern(\"MM-dd\")"),
        )
        assertEquals(listOf("forLanguageTag ("), named("Locale.forLanguageTag(\"en-US\").let { it.language }"))
        assertEquals(
            emptyList<String>(),
            named(
                "val language = Locale.getDefault(Locale.Category.FORMAT).language\n" +
                    "val locales = ConfigurationCompat.getLocales(context.resources.configuration)\n" +
                    "val count = NumberFormat.getIntegerInstance().format(12)",
            ),
        )
        assertEquals(
            emptyList<String>(),
            named("// Was String.format(Locale.US, \"${dollar}%.1f MB\"), and ofPattern(\"MM-dd HH:mm\").\n/* Locale.US */ val note = \"says Locale.US and SimpleDateFormat(\""),
        )
    }

    private fun named(source: String): List<String> = namedLocale.findAll(code(source)).map { it.value }.toList() +
        namedPattern.findAll(code(source)).map { it.value }.toList()
}
