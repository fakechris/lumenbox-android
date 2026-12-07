package com.lumenopen.lumenbox.app.i18n

// The compiler's own classes, as its embeddable artifact ships them: IntelliJ's are under `org.jetbrains.kotlin`.
import org.jetbrains.kotlin.com.intellij.openapi.Disposable
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.PsiFileFactory
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtContainerNodeForControlStructureBody
import org.jetbrains.kotlin.psi.KtEscapeStringTemplateEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtStringTemplateEntry
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.idea.KotlinLanguage
import java.nio.file.Path

/**
 * A string literal as a Kotlin file writes it (`INV-2764`).
 *
 * @property text what stands between the quotes, templates left as written.
 * @property raw a raw string, between three quotes.
 * @property static the same with every template (`$name`, `${…}`) taken out and a [TEMPLATE] left in its place,
 * escapes read as the compiler reads them: what the person reads when nothing is filled in.
 * @property call where the literal stands as an argument: the call whose parentheses it is in — as written, `Text`,
 * `Toast.makeText`, `ClipData.newPlainText`. A call inside an argument is the literal's own call, not the outer one,
 * and a string inside another's template has that string's place. Null in a block, in a lambda, in an index, bare,
 * and in a declaration's default, which is no call.
 * @property index in a call: how many arguments were given before it, named or not; -1 elsewhere.
 * @property argument the name it is given, assigned or declared under — the `text` of `text = "…"`, of `text = … ?: "…"`,
 * of `val text = "…"` — null where it stands bare, and in a declaration's default (`text: String = "…"`).
 */
data class KotlinStringLiteral(
    val file: Path,
    val line: Int,
    val text: String,
    val raw: Boolean,
    val static: String,
    val call: String? = null,
    val index: Int = -1,
    val argument: String? = null,
) {
    /** Whether a person could read a word of it: a letter or a digit outside the templates. */
    val saysSomething: Boolean
        get() = static.any { it != TEMPLATE && it.isLetterOrDigit() }

    /** Where it is, for a message: the path from the module and its line. */
    fun where(root: Path): String = "${root.relativize(file)}:${line}"

    companion object {
        /** The mark a template leaves in [static]. */
        const val TEMPLATE = '\u0000'
    }
}

/**
 * Reads the string literals of a Kotlin file with the compiler's own reader (`INV-2764`): what the file says is what
 * the compiler is told, so a comment, an escape, a bracket inside an earlier argument's string or a newline in the
 * middle of a call cannot make the gate see another file. The tree the compiler builds says where each literal stands.
 */
object KotlinStringLiterals {
    /** The compiler's reader, started once for the run of the tests. */
    private val reader: Disposable = Disposer.newDisposable()
    private val project by lazy {
        KotlinCoreEnvironment.createForProduction(reader, CompilerConfiguration(), EnvironmentConfigFiles.JVM_CONFIG_FILES).project
    }

    fun scan(file: Path, source: String): List<KotlinStringLiteral> {
        val parsed = PsiFileFactory.getInstance(project)
            .createFileFromText(file.fileName.toString(), KotlinLanguage.INSTANCE, source) as KtFile
        val lineStarts = lineStarts(source)
        // A string inside another's template comes first: it ends first.
        val templates = PsiTreeUtil.collectElementsOfType(parsed, KtStringTemplateExpression::class.java)
        return templates.sortedBy { it.node.startOffset + it.node.textLength }.map { template ->
            val offset = template.node.startOffset
            val (text, read) = written(template, parsed.text)
            val place = placeOf(template)
            KotlinStringLiteral(
                file = file,
                line = 1 + lineStarts.binarySearch(offset).let { if (it >= 0) it else -it - 2 },
                text = text,
                raw = template.node.firstChildNode.textLength == 3,
                static = read,
                call = place.call,
                index = place.index,
                argument = place.argument,
            )
        }
    }

    private class Place(val call: String?, val index: Int, val argument: String?)

    /** The call's name as written: `Text`, `Toast.makeText`, `cm.setPrimaryClip`. */
    private fun KtCallExpression.name(): String? {
        val callee = calleeExpression?.text ?: return null
        var written: KtExpression = this
        while (true) {
            val qualified = written.parent as? KtDotQualifiedExpression ?: break
            if (qualified.selectorExpression !== written) break
            written = qualified
        }
        val receiver = (written as? KtDotQualifiedExpression)?.receiverExpression?.text
        return if (receiver == null) callee else "$receiver.$callee"
    }

    /**
     * Where the literal stands. Walking up from it, an expression that only wraps it is passed through — a pair of
     * parentheses, a comment, a branch of an `if` or of a `when`, a join with `+`, a fallback with `?:`; the literal
     * is as much the argument's as it would be bare. An operation that turns the literal into something else is not
     * passed through: a comparison answers yes or no, and the word it looks at never reaches the screen.
     */
    private fun placeOf(literal: KtStringTemplateExpression): Place {
        var node: PsiElement = literal
        while (true) {
            val parent = node.parent ?: return Place(null, -1, null)
            when {
                // Inside another string's template: it is as much what that string says as the words around it.
                parent is KtStringTemplateEntry -> node = parent.parent
                parent is KtParenthesizedExpression && parent.expression === node -> node = parent
                parent is KtContainerNodeForControlStructureBody -> node = parent
                parent is KtIfExpression && node !== parent.condition -> node = parent
                parent is KtWhenEntry && node === parent.expression && parent.parent is KtWhenExpression -> node = parent.parent
                // A join and a fallback keep the words; a comparison (`==`, `in`, `&&`) does not.
                parent is KtBinaryExpression && (parent.operationToken == KtTokens.PLUS || parent.operationToken == KtTokens.ELVIS) -> node = parent
                parent is KtValueArgument -> {
                    val call = (parent.parent as? KtValueArgumentList)?.parent as? KtCallExpression
                    return Place(
                        call = call?.name(),
                        index = call?.valueArgumentList?.arguments?.indexOf(parent) ?: -1,
                        argument = parent.getArgumentName()?.asName?.asString(),
                    )
                }
                parent is KtProperty && node === parent.initializer -> return Place(null, -1, parent.name)
                // Assigned to a name: `text = "…"`, wherever it stands. (An operand of a comparison is not.)
                parent is KtBinaryExpression && node === parent.right && KtTokens.ALL_ASSIGNMENTS.contains(parent.operationToken) -> {
                    val name = parent.left as? KtNameReferenceExpression
                    return Place(null, -1, name?.getReferencedName())
                }
                // No call: a block, a lambda, an index, a value chosen in a `when` — and a declaration's default
                // (`text: String = "…"`), whose name before the `=` is its type.
                else -> return Place(null, -1, null)
            }
        }
    }

    /**
     * What stands between the quotes, as written and as read. A string that never closes ends where the compiler
     * stops reading it: at the end of its line.
     */
    private fun written(template: KtStringTemplateExpression, source: String): Pair<String, String> {
        val node = template.node
        // Three quotes open a raw string, one a regular string; the same number closes it.
        val quotes = node.firstChildNode.textLength
        val from = node.startOffset + quotes
        val closed = node.lastChildNode.elementType == KtTokens.CLOSING_QUOTE
        val to = node.startOffset + node.textLength - if (closed) quotes else 0
        val text = source.substring(from.coerceAtMost(source.length), to.coerceAtMost(source.length))
        val read = buildString {
            for (entry in template.entries) {
                when (entry) {
                    is KtLiteralStringTemplateEntry -> append(entry.text)
                    is KtEscapeStringTemplateEntry -> append(read(entry.text))
                    else -> append(KotlinStringLiteral.TEMPLATE)
                }
            }
        }
        return text to read.toString()
    }

    /** An escape as the compiler reads it: `\n` a newline, `\u4e2d` the character it names, `\"` a quote, `\\$` a dollar. */
    private fun read(escape: String): String = when {
        escape.startsWith("\\u") -> String(Character.toChars(escape.substring(2).toInt(16)))
        escape == "\\n" -> "\n"
        escape == "\\t" -> "\t"
        escape == "\\r" -> "\r"
        escape == "\\b" -> "\b"
        else -> escape.substring(1)
    }

    /** Where each line of the source begins. */
    private fun lineStarts(source: String): IntArray {
        val starts = ArrayList<Int>()
        starts += 0
        for (i in source.indices) {
            if (source[i] == '\n') starts += i + 1
        }
        return starts.toIntArray()
    }
}
