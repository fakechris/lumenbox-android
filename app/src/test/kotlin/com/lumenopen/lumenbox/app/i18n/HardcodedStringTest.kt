package com.lumenopen.lumenbox.app.i18n

import org.junit.jupiter.api.Assertions.assertEquals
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

    /** The literals of a piece of code that a person reads, as the gate reads it over a file. */
    private fun sentences(code: String): List<String> =
        KotlinStringLiterals.scan(Path.of("Example.kt"), code).filter(::shownToAPerson).map { it.text }

    @Test
    fun `a literal is a person's when it has Chinese, or is handed as it is to what puts it on the screen`() {
        val dollar = '$'
        // Chinese, wherever the literal stands — in a call that shows nothing too.
        assertEquals(listOf("发送"), sentences("val draft = \"发送\""))
        assertEquals(listOf("发送"), sentences("Button(onClick = onClick) {\n    Text(\"发送\")\n}"))
        assertEquals(listOf("${dollar}name · 离线只读"), sentences("val hint = \"${dollar}name · 离线只读\""))
        // Compose's `Text(…)`, its text in place or by name — on one line or on several, with a call
        // among the arguments, with a bracket of its own inside an earlier argument's string.
        assertEquals(listOf("Send"), sentences("Text(\"Send\")"))
        assertEquals(listOf("Send"), sentences("Text(text = \"Send\")"))
        assertEquals(listOf("Send"), sentences("Text(modifier = Modifier, text = \"Send\")"))
        assertEquals(listOf("Send"), sentences("Text(modifier = Modifier.padding(4.dp), text = \"Send\")"))
        assertEquals(listOf("Send"), sentences("Text(content = { Box {} }, text = \"Send\")"))
        assertEquals(listOf("Send"), sentences("Text(\n    modifier = Modifier,\n    color = Color.Red,\n    text = \"Send\",\n)"))
        assertEquals(listOf("Send"), sentences("Text(modifier = Modifier.testTag(\"(\"), text = \"Send\")"))
        assertEquals(listOf("a)", "Send"), sentences("Text(text = \"a)\" + \"Send\")"))
        assertEquals(listOf("Draft", "Send"), sentences("Text(text = if (editing) \"Draft\" else \"Send\")"))
        // What these calls are given, they put on the screen — and the name that shows what is
        // assigned under it.
        assertEquals(listOf("Close"), sentences("Icon(contentDescription = \"Close\")"))
        assertEquals(listOf("Close"), sentences("Box(Modifier.clickable(onClick = onClick) { }.also { it.contentDescription(\"Close\") })"))
        assertEquals(listOf("Close"), sentences("val contentDescription = \"Close\""))
        assertEquals(listOf("Signed out"), sentences("Notification.Builder(context).setContentTitle(\"Signed out\")"))
        assertEquals(listOf("Allow"), sentences("AlertDialog(context).setPositiveButton(\"Allow\") { _, _ -> }"))
        // A toast's sentence is its text: the second argument, the context being the first — or by
        // its name. A string where the context goes is not the sentence.
        assertEquals(listOf("Signed out"), sentences("Toast.makeText(context, \"Signed out\", Toast.LENGTH_SHORT).show()"))
        assertEquals(listOf("Signed out"), sentences("Toast.makeText(this@MainActivity, \"Signed out\", Toast.LENGTH_SHORT).show()"))
        assertEquals(listOf("Signed out"), sentences("with(Toast.makeText(context, \"Signed out\", 0)) { show() }"))
        assertEquals(listOf("Signed out"), sentences("Toast.makeText(context, text = \"Signed out\", duration = Toast.LENGTH_SHORT).show()"))
        assertEquals(listOf("Signed out"), sentences("Toast.makeText(\"context\", \"Signed out\", 1)"))

        // Not a person's: another call whose name merely ends the same way; a `text` another call
        // takes, or one assigned inside a block; a name chosen in a `when`; a key; a path; a
        // template alone; marks alone.
        assertEquals(emptyList<String>(), sentences("cm.setPrimaryClip(ClipData.newPlainText(\"code\", code))"))
        assertEquals(emptyList<String>(), sentences("cm.setPrimaryClip(ClipData.newPlainText(text = \"code\", code))"))
        assertEquals(emptyList<String>(), sentences("Label(text = \"Send\")"))
        assertEquals(emptyList<String>(), sentences("Label(modifier = Modifier, text = \"Send\")"))
        assertEquals(emptyList<String>(), sentences("Box {\n    text = \"Send\"\n}"))
        // …nor a declaration's default, which is no call — nor a value a name was given in a file
        // that has no call in it at all.
        assertEquals(emptyList<String>(), sentences("fun Section(text: String = \"Send\")"))
        assertEquals(emptyList<String>(), sentences("val text: String = \"protocol_token\""))
        assertEquals(emptyList<String>(), sentences("val text = \"protocol_token\"\n"))
        assertEquals(emptyList<String>(), sentences("MessageRole.ASSISTANT -> \"Agent\""))
        assertEquals(emptyList<String>(), sentences("summary?.agentName ?: summary?.agentId ?: \"Agent\""))
        assertEquals(emptyList<String>(), sentences("const val EXTRA_CONN_ID = \"connId\""))
        assertEquals(emptyList<String>(), sentences("val page = get(\"/api/v1/conversations?limit=50\")"))
        assertEquals(emptyList<String>(), sentences("Text(\"${dollar}count\")"))
        assertEquals(emptyList<String>(), sentences("Text(\"· · ·\")"))
        assertEquals(emptyList<String>(), sentences("Text(modifier = Modifier.testTag(\"(\"), text = \"\")"))
        // A literal given to a call inside the text's own argument is that call's, not the text's —
        // and one inside a lambda there is no call's at all.
        assertEquals(emptyList<String>(), sentences("Text(text = listOf(\"Send\").joinToString())"))
        assertEquals(emptyList<String>(), sentences("Text(text = remember { \"Send\" })"))
        assertEquals(emptyList<String>(), sentences("Toast.makeText(context, labelOf(\"Signed in\"), 1)"))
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
