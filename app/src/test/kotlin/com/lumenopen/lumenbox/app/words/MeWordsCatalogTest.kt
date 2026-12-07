package com.lumenopen.lumenbox.app.words

import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.i18n.RepoRoot
import com.lumenopen.lumenbox.app.i18n.ResourceEntry
import com.lumenopen.lumenbox.app.i18n.StringResources
import com.lumenopen.lumenbox.me.ConnectionStatus
import com.lumenopen.lumenbox.me.NotificationStage
import com.lumenopen.lumenbox.me.StageFix
import com.lumenopen.lumenbox.me.StageVerdict
import com.lumenopen.lumenbox.me.TextSize
import com.lumenopen.lumenbox.me.ThemeMode
import com.lumenopen.lumenbox.storage.InstallationConnection
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Every code the 「我」 tab names with one — each connection status for both installation kinds,
 * every notification stage, verdict and fix, every theme and text size — has its sentence in the
 * resources, in English and in Simplified Chinese alike (`INV-2763`): core gives the kind, the app
 * gives the words, and `MeWords` is the one mapping both readers go through.
 */
class MeWordsCatalogTest {
    private val res: Path = RepoRoot.path.resolve("app/src/main/res")
    private val english = StringResources.read(StringResources.directories(res).getValue(""))
    private val chinese = StringResources.directories(res)
        .filterKeys { it.startsWith("zh") }
        .values.map(StringResources::read)

    @Test
    fun `every connection status has its sentence in both languages, for both kinds`() {
        val macName = "a-mac"
        val lastSeen = "a moment ago"
        val everyKind = InstallationConnection.Kind.entries
        val everyStatus = buildList {
            for (kind in everyKind) {
                for (status in EVERY_STATUS) {
                    add(Triple(status, kind, null as String?))
                }
            }
            // A last-seen time known changes the sentence of the two states that carry one.
            for (kind in everyKind) {
                add(Triple(ConnectionStatus.MacAsleep(lastSeen), kind, lastSeen))
                add(Triple(ConnectionStatus.Away(lastSeen), kind, lastSeen))
            }
        }
        assertCovered(everyStatus) { (status, kind, lastSeen) ->
            status.resAndArgs(kind, macName, lastSeen).first
        }
    }

    @Test
    fun `every notification stage has its name and its sentence in both languages`() {
        assertCovered(NotificationStage.entries) { it.nameRes() }
        assertCovered(NotificationStage.entries) { it.sentenceRes() }
    }

    @Test
    fun `every verdict has its word in both languages`() {
        assertCovered(StageVerdict.entries) { it.labelRes() }
    }

    @Test
    fun `every fix has its words in both languages — a button or a sentence, never nothing`() {
        assertCovered(StageFix.entries.filter { it != StageFix.NONE }) { fix ->
            fix.buttonRes() ?: fix.sentenceRes() ?: error("$fix has no words")
        }
        // NONE is the one fix with no words on purpose: its link passes, or nothing can be done.
        assertEquals(null, StageFix.NONE.buttonRes())
        assertEquals(null, StageFix.NONE.sentenceRes())
    }

    @Test
    fun `every theme and text size has its word in both languages`() {
        assertCovered(ThemeMode.entries) { it.labelRes() }
        assertCovered(TextSize.entries) { it.labelRes() }
    }

    @Test
    fun `the Chinese of the tab never says a connection failed`() {
        for (catalog in chinese) {
            for ((name, entry) in catalog.filterKeys { it.startsWith("me_") }) {
                for (text in entry.texts.values) {
                    assertTrue(!text.contains("连接失败")) { "Chinese «$name» says a connection failed: $text" }
                }
            }
        }
    }

    /** Each code resolves to a declared string that every language's catalog carries with words in it. */
    private fun <T> assertCovered(codes: List<T>, resId: (T) -> Int) {
        val problems = ArrayList<String>()
        for (code in codes) {
            val name = stringName(resId(code))
            val entry = english[name]
            if (entry == null) {
                problems += "values/ has no «$name»"
                continue
            }
            if (entry.kind != ResourceEntry.Kind.STRING) problems += "«$name» is not a string"
            if (entry.texts.getValue("").isBlank()) problems += "values/«$name» is empty"
            for (catalog in chinese) {
                val translated = catalog[name]
                if (translated == null) problems += "a Chinese catalog has no «$name»"
                else if (translated.texts.values.any(String::isBlank)) problems += "Chinese «$name» is empty"
            }
        }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") }
    }

    /** The resource name a generated `R.string` id stands for, read off the class's own fields. */
    private fun stringName(resId: Int): String =
        R.string::class.java.fields.firstOrNull { it.getInt(null) == resId }?.name
            ?: error("no R.string field holds $resId")

    private companion object {
        val EVERY_STATUS: List<ConnectionStatus> = listOf(
            ConnectionStatus.Direct,
            ConnectionStatus.Relay,
            ConnectionStatus.Reconnecting,
            ConnectionStatus.MacAsleep(null),
            ConnectionStatus.Away(null),
            ConnectionStatus.Pairing,
            ConnectionStatus.SignInExpired,
            ConnectionStatus.ServerUnreachable,
            ConnectionStatus.UntrustedCertificate,
            ConnectionStatus.NotSetUp,
        )
    }
}
