package com.lumenopen.lumenbox.app.i18n

/**
 * Whether a literal is a sentence a person reads on the screen (`INV-2764`): it has Chinese in
 * it, or it is handed, as it is, to a call that puts what it is given on the screen. A word put on
 * the screen some other way — a name chosen in a `when`, a value read from a field — is not known
 * here; `hardcoded-strings.tsv` and reading the code cover those.
 */
internal fun shownToAPerson(literal: KotlinStringLiteral): Boolean {
    if (!literal.saysSomething) return false
    if (HAN.containsMatchIn(literal.static)) return true
    // Compose's own `Text(…)`: not the end of another name, as `ClipData.newPlainText(…)` is.
    if (COMPOSE_TEXT.containsMatchIn(literal.before)) return true
    // … its `text` named, after other arguments: `Text(modifier = Modifier, text = `.
    if (NAMED_TEXT.containsMatchIn(literal.before) && insideTextCall(literal.before)) return true
    return SHOWN_BY.any { literal.before.endsWith(it) } || TOAST.containsMatchIn(literal.before)
}

private val HAN = Regex("""[\u3400-\u9fff]""")
private val COMPOSE_TEXT = Regex("""(^|[^A-Za-z0-9_.])Text\($""")
private val NAMED_TEXT = Regex("""\btext\s*=\s*$""")
private val PART_OF_A_NAME = Regex("""[A-Za-z0-9_.]""")

/**
 * Whether a `text =` stands inside the parentheses of Compose's `Text(…)`: back from it to the
 * parenthesis that opens what it stands in, past the parentheses and braces of the arguments
 * before it. Another call's — `Label(text = `, `newPlainText(text = ` — is not. Where the call
 * began further back than the code kept, it is said so: the gate errs towards a person's sentence.
 */
private fun insideTextCall(before: String): Boolean {
    val at = NAMED_TEXT.find(before)?.range?.first ?: return false
    var depth = 0
    for (i in at - 1 downTo 0) {
        when (before[i]) {
            ')', '}' -> depth++
            '{' -> if (depth == 0) return false else depth--
            '(' -> if (depth == 0) {
                val name = i - 4
                return name >= 0 && before.startsWith("Text", name) && (name == 0 || !PART_OF_A_NAME.matches(before[name - 1].toString()))
            } else depth--
        }
    }
    return true
}

/** The assignments and calls that put what they are given on the screen. */
private val SHOWN_BY = listOf(
    "contentDescription =", "contentDescription(", "AnnotatedString(",
    "setContentTitle(", "setContentText(", "setSubText(", "setContentInfo(", "setTicker(",
    "setSummaryText(", "setBigContentTitle(", "setTitle(", "setMessage(", "setText(", "setHint(",
    "setPositiveButton(", "setNegativeButton(", "setNeutralButton(",
)

/** A toast's second argument is its sentence: the context is the first, the literal is next. */
private val TOAST = Regex("""Toast\.makeText\(\s*[^,()]+,\s*$""")
