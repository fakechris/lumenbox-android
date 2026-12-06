package com.lumenopen.lumenbox.app.i18n

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * No sentence a person reads is written into the code (`INV-2764`): it comes from the resources, in every
 * language. What is still written into the code is listed in `hardcoded-strings.tsv`, and the list can only
 * get shorter — a new sentence fails here even before anyone runs the app in another language.
 */
class HardcodedStringTest {
    /** Where the code is: the app's and the library's main sources, from the repository's root. */
    private val sources: List<Path> = listOf("app/src/main/kotlin", "core/src/main/kotlin").map { RepoRoot.path.resolve(it) }
    private val baselineFile: Path = RepoRoot.path.resolve("app/src/test/resources/i18n/hardcoded-strings.tsv")

    private val label = Regex("""android:label="([^"]*)"""")

    /** Every literal a person would read, as the baseline writes them: the file from the repository's root, a tab, the literal. */
    private fun writtenIntoTheCode(): Set<String> = sources.flatMap { root ->
        filesUnder(root, ".kt").flatMap { file ->
            KotlinStringLiterals.scan(file, readText(file)).filter(::shownToAPerson)
                .map { "${RepoRoot.path.relativize(it.file)}\t${escape(it.text)}" }
        }
    }.toSet()

    @Test
    fun `a literal is a person's when it has Chinese, or is handed as it is to what puts it on the screen`() {
        fun literal(text: String, before: String, static: String = text) = KotlinStringLiteral(Path.of("x"), 1, text, false, static, before)
        assertTrue(shownToAPerson(literal("发送", "Button {")))
        assertTrue(shownToAPerson(literal("\u0000 · 离线只读", "Text(", static = "\u0000 · 离线只读")))
        assertTrue(shownToAPerson(literal("Send", "Text(")))
        assertTrue(shownToAPerson(literal("Send", "title = {\n                Text(")))
        // Compose's `Text(…)`, its text named after other arguments — on one line or on several,
        // with a call among them.
        assertTrue(shownToAPerson(literal("Send", "Text(text =")))
        assertTrue(shownToAPerson(literal("Send", "Text(modifier = Modifier, text =")))
        assertTrue(shownToAPerson(literal("Send", "Text(modifier = Modifier.padding(4.dp), text =")))
        assertTrue(shownToAPerson(literal("Send", "Text(\n                modifier = Modifier,\n                color = Color.Red,\n                text =")))
        assertTrue(shownToAPerson(literal("Close", "Text(content = { Box {} }, text =")))
        assertTrue(shownToAPerson(literal("Close", "contentDescription =")))
        assertTrue(shownToAPerson(literal("Close", "\n                .clickable(onClick = onClick) { }.also { it.contentDescription(")))
        assertTrue(shownToAPerson(literal("Signed out", "Toast.makeText(context, ")))
        assertTrue(shownToAPerson(literal("Signed out", "Toast.makeText(this@MainActivity, ")))

        // Not a person's: another call whose name merely ends the same way, a name chosen in a
        // `when`, a key, a path, a template alone, marks alone.
        assertFalse(shownToAPerson(literal("code", "cm.setPrimaryClip(ClipData.newPlainText(")))
        // … nor is a `text` another call takes, or one assigned inside a block.
        assertFalse(shownToAPerson(literal("Send", "Label(text =")))
        assertFalse(shownToAPerson(literal("Send", "Label(modifier = Modifier, text =")))
        assertFalse(shownToAPerson(literal("code", "cm.setPrimaryClip(ClipData.newPlainText(text =")))
        assertFalse(shownToAPerson(literal("Send", "Box {\n    text =")))
        assertFalse(shownToAPerson(literal("Agent", "MessageRole.ASSISTANT ->")))
        assertFalse(shownToAPerson(literal("Agent", "summary?.agentName ?: summary?.agentId ?:")))
        assertFalse(shownToAPerson(literal("connId", "const val EXTRA_CONN_ID =")))
        assertFalse(shownToAPerson(literal("/api/v1/conversations?limit=50", "try await get(")))
        assertFalse(shownToAPerson(literal("\${count}", "\${count}", static = "\u0000")))
        assertFalse(shownToAPerson(literal("· · ·", "Text(")))
    }

    private fun baseline(): Set<String> = if (Files.exists(baselineFile)) {
        Files.readAllLines(baselineFile).filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
    } else {
        emptySet()
    }

    @Test
    fun `no sentence a person reads is written into the code`() {
        val added = writtenIntoTheCode() - baseline()
        assertTrue(added.isEmpty()) {
            "written into the code since hardcoded-strings.tsv was last cut down — put each in res/values and values-zh, " +
                "and read it with stringResource (README, Strings and languages):\n" + added.sorted().joinToString("\n")
        }
    }

    @Test
    fun `the baseline lists only what is still written into the code`() {
        val gone = baseline() - writtenIntoTheCode()
        assertTrue(gone.isEmpty()) { "no longer in the code: remove from hardcoded-strings.tsv\n" + gone.sorted().joinToString("\n") }
    }

    @Test
    fun `the app's name on the screen is a resource, not a word in the manifest`() {
        val labels = label.findAll(readText(RepoRoot.path.resolve("app/src/main/AndroidManifest.xml"))).map { it.groupValues[1] }.toList()
        assertTrue(labels.isNotEmpty(), "the application has a label")
        assertTrue(labels.all { it.startsWith("@string/") }) { "labels in AndroidManifest.xml: $labels" }
    }

    private fun escape(text: String): String = buildString {
        for (c in text) {
            when (c) {
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
    }
}
