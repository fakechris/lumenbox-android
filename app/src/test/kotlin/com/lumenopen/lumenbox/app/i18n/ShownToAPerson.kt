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
    return SHOWN_BY.any { literal.before.endsWith(it) } || TOAST.containsMatchIn(literal.before)
}

private val HAN = Regex("""[\u3400-\u9fff]""")
private val COMPOSE_TEXT = Regex("""(^|[^A-Za-z0-9_.])Text\($""")

/** The assignments and calls that put what they are given on the screen. */
private val SHOWN_BY = listOf(
    "contentDescription =", "contentDescription(", "AnnotatedString(",
    "setContentTitle(", "setContentText(", "setSubText(", "setContentInfo(", "setTicker(",
    "setSummaryText(", "setBigContentTitle(", "setTitle(", "setMessage(", "setText(", "setHint(",
    "setPositiveButton(", "setNegativeButton(", "setNeutralButton(",
)

/** A toast's second argument is its sentence: the context is the first, the literal is next. */
private val TOAST = Regex("""Toast\.makeText\(\s*[^,()]+,\s*$""")
