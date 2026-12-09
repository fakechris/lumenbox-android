package com.lumenopen.lumenbox.app.words

import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.i18n.ResourceEntry
import com.lumenopen.lumenbox.app.i18n.StringResources
import com.lumenopen.lumenbox.share.ShareRejectionProblem
import com.lumenopen.lumenbox.share.ShareSendProblem
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Every reason a shared thing was left out, and every reason a share could not be sent, has a
 * sentence in the resources, in English and in Simplified Chinese alike (`INV-2276`, `INV-2764`).
 */
class ShareWordsCatalogTest {
    private val res: Path = com.lumenopen.lumenbox.app.i18n.RepoRoot.path.resolve("app/src/main/res")
    private val english = StringResources.read(StringResources.directories(res).getValue(""))
    private val chinese = StringResources.directories(res)
        .filterKeys { it.startsWith("zh") }
        .values.map(StringResources::read)

    @Test
    fun `every reason a shared thing was left out has its sentence in both languages`() {
        assertCovered(ShareRejectionProblem.entries) { it.res() }
    }

    @Test
    fun `every reason a share could not be sent has its sentence in both languages`() {
        assertCovered(ShareSendProblem.entries) { it.res() }
    }

    private fun <T : Enum<T>> assertCovered(reasons: List<T>, resId: (T) -> Int) {
        val problems = ArrayList<String>()
        for (reason in reasons) {
            val name = stringName(resId(reason))
            val entry = english[name]
            if (entry == null) {
                problems += "values/ has no «$name» for ${reason.name}"
                continue
            }
            if (entry.kind != ResourceEntry.Kind.STRING) problems += "«$name» is not a string"
            if (entry.texts.getValue("").isBlank()) problems += "values/«$name» is empty"
            for (catalog in chinese) {
                val translated = catalog[name]
                if (translated == null) problems += "a Chinese catalog has no «$name» for ${reason.name}"
                else if (translated.texts.values.any(String::isBlank)) problems += "Chinese «$name» is empty"
            }
        }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") }
    }

    private fun stringName(resId: Int): String =
        R.string::class.java.fields.firstOrNull { it.getInt(null) == resId }?.name
            ?: error("no R.string field holds $resId")
}
