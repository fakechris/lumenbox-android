package com.lumenopen.lumenbox.app.i18n

/**
 * Whether a literal is a sentence a person reads on the screen (`INV-2764`): it has Chinese in
 * it, or it stands where what it is is put on the screen — Compose's own `Text(…)`, a call that
 * shows what it is given, a name that shows what is assigned under it, a toast's sentence. Where
 * a literal stands is read off the file's own brackets as it is read (`KotlinStringLiteral.call`),
 * strings and comments skipped on the way: a bracket inside an earlier argument's string does not
 * mislead. A word put on the screen some other way — a name chosen in a `when`, a value read from
 * a field — is not known here; `hardcoded-strings.tsv` and reading the code cover those.
 */
internal fun shownToAPerson(literal: KotlinStringLiteral): Boolean {
    if (!literal.saysSomething) return false
    if (HAN.containsMatchIn(literal.static)) return true
    // The name that shows what is assigned under it, wherever it stands.
    if (literal.argument == "contentDescription") return true
    val call = literal.call ?: return false
    // Compose's own `Text(…)`, its text — given in place, or by name after other arguments. Not
    // another call whose name merely ends the same way, as `ClipData.newPlainText(…)` does.
    if (call == "Text" && (literal.argument == null || literal.argument == "text")) return true
    // What these calls are given, they put on the screen.
    if (call.substringAfterLast('.') in SHOWING) return true
    // A toast's sentence is its text: the second argument, the context being the first — or by its name.
    return call == "Toast.makeText" && ((literal.argument == null && literal.index == 1) || literal.argument == "text")
}

private val HAN = Regex("""[\u3400-\u9fff]""")

/** The calls that put what they are given on the screen, by the last of their name. */
private val SHOWING = setOf(
    "contentDescription", "AnnotatedString",
    "setContentTitle", "setContentText", "setSubText", "setContentInfo", "setTicker",
    "setSummaryText", "setBigContentTitle", "setTitle", "setMessage", "setText", "setHint",
    "setPositiveButton", "setNegativeButton", "setNeutralButton",
)
