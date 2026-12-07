package com.lumenopen.lumenbox.app.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * The string resources as a whole (`INV-2764`): every string in every language, each leaving the same blanks
 * to be filled in.
 */
class StringResourceCatalogTest {
    private val res: Path = RepoRoot.path.resolve("app/src/main/res")
    private val directories = StringResources.directories(res)
    private val default = StringResources.read(directories.getValue(""))
    private val name = Regex("^[a-z][a-z0-9_]*$")
    private val declaredLocale = Regex("""<locale android:name="([^"]+)"""")
    private val languageOf = { tag: String -> tag.substringBefore('-') }

    @Test
    fun `there is a default language and Simplified Chinese beside it`() {
        assertTrue(directories.containsKey(""), "values/ is the default language")
        assertTrue(directories.keys.any { languageOf(it) == "zh" }, "a Chinese values directory; found ${directories.keys}")
        assertTrue(default.values.any { it.kind == ResourceEntry.Kind.STRING }, "the default resources were read")
    }

    @Test
    fun `every translatable string is in every language, and no language has one of its own`() {
        val translatable = default.filterValues { it.translatable }.keys
        for (language in directories.keys - "") {
            val locale = StringResources.read(directories.getValue(language))
            val missing = translatable - locale.keys
            val extra = locale.keys - translatable
            assertTrue(missing.isEmpty()) { "$language is missing: ${missing.sorted()}" }
            assertTrue(extra.isEmpty()) { "$language has what the default does not have, or does not translate: ${extra.sorted()}" }
            for ((name, entry) in locale) {
                assertTrue(entry.translatable == default.getValue(name).translatable) { "$language/«$name» disagrees with the default on whether it is translated" }
                assertTrue(entry.kind == default.getValue(name).kind) { "$language/«$name» is a ${entry.kind}, the default a ${default.getValue(name).kind}" }
            }
        }
    }

    @Test
    fun `in the default language a plural leaves the same blanks in every form of it, and no string mixes its blanks`() {
        val problems = default.flatMap { (name, entry) -> formProblems(name, entry) }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") }
    }

    @Test
    fun `a plural says the same of its blanks in every form, and an array's items are sentences of their own`() {
        val dollar = '$'
        val item = ResourceEntry("item", ResourceEntry.Kind.STRING, true, mapOf("" to "One item"))
        assertEquals(emptyList<String>(), formProblems("item", item))
        assertEquals(listOf("values/«item» mixes positioned and unpositioned arguments"), formProblems("item", item.copy(texts = mapOf("" to "%1${dollar}s of %d"))))
        // One item may leave a blank where another leaves none: they are not forms of one sentence.
        val array = ResourceEntry("array", ResourceEntry.Kind.ARRAY, true, mapOf("0" to "Static", "1" to "About %1${dollar}s"))
        assertEquals(emptyList<String>(), formProblems("array", array))
        val plural = ResourceEntry("count", ResourceEntry.Kind.PLURAL, true, mapOf("one" to "%d item", "other" to "%d items"))
        assertEquals(emptyList<String>(), formProblems("count", plural))
        assertEquals(
            listOf("values/«count»: {one=%d item, other=%s items}"),
            formProblems("count", plural.copy(texts = mapOf("one" to "%d item", "other" to "%s items"))),
        )
    }

    /**
     * What is wrong with one entry of the default language: a plural whose forms do not leave the same blanks, a text
     * that names some blanks by position and leaves others in passing.
     */
    private fun formProblems(name: String, entry: ResourceEntry): List<String> {
        val problems = ArrayList<String>()
        if (entry.kind == ResourceEntry.Kind.PLURAL && entry.texts.values.map { StringResources.formatArguments(it) }.distinct().size > 1) {
            problems += "values/«$name»: ${entry.texts}"
        }
        if (entry.texts.values.any { StringResources.mixesPositionedAndUnpositioned(it) }) problems += "values/«$name» mixes positioned and unpositioned arguments"
        return problems
    }

    @Test
    fun `a blank is read with its flags, width and precision, and a place used twice keeps both of its blanks`() {
        val dollar = '$'
        assertEquals(mapOf(1 to setOf('s'), 2 to setOf('d')), StringResources.formatArguments("%1${dollar}s of %2${dollar}d"))
        assertEquals(mapOf(1 to setOf('s'), 2 to setOf('d')), StringResources.formatArguments("%2${dollar}d of %1${dollar}s"))
        assertEquals(mapOf(1 to setOf('f')), StringResources.formatArguments("%1${dollar}.2f kg"))
        assertEquals(mapOf(1 to setOf('d'), 2 to setOf('s')), StringResources.formatArguments("%,d kg (%-8s)"))
        assertEquals(mapOf(1 to setOf('f'), 2 to setOf('d')), StringResources.formatArguments("%08.3f km in %5d min"))
        // A percent that is words leaves nothing: `50% off`. One that is a sign is written twice.
        assertEquals(emptyMap<Int, Set<Char>>(), StringResources.formatArguments("50% off"))
        assertEquals(mapOf(1 to setOf('d')), StringResources.formatArguments("%d%%"))
        assertEquals(emptyMap<Int, Set<Char>>(), StringResources.formatArguments("100%% sure"))
        // A place used twice, either way round: the same blanks. A language that leaves one out is seen.
        assertEquals(
            StringResources.formatArguments("%1${dollar}d (%1${dollar}s)"),
            StringResources.formatArguments("%1${dollar}s（%1${dollar}d）"),
        )
        assertTrue(StringResources.formatArguments("%1${dollar}s") != StringResources.formatArguments("%1${dollar}d %1${dollar}s"))
        // The flag `<` fills its blank with the argument before it, and takes no place of its own.
        assertEquals(mapOf(2 to setOf('d', 'x')), StringResources.formatArguments("%2${dollar}d (%<x)"))
        assertEquals(mapOf(1 to setOf('s'), 2 to setOf('d', 'f')), StringResources.formatArguments("%s %2${dollar}d (%<f)"))
        // `%n` is a line separator and `%%` a percent sign: neither is filled, neither takes a place.
        assertEquals(mapOf(1 to setOf('d'), 2 to setOf('s')), StringResources.formatArguments("%d%n%s"))
        assertEquals(mapOf(1 to setOf('d'), 2 to setOf('s')), StringResources.formatArguments("%d%% of %s"))
    }

    @Test
    fun `blanks named by position and left in passing are told apart, from each other and from words`() {
        val dollar = '$'
        assertTrue(StringResources.mixesPositionedAndUnpositioned("%1${dollar}s and %d"))
        assertTrue(StringResources.mixesPositionedAndUnpositioned("%2${dollar}s, %5d"))
        assertFalse(StringResources.mixesPositionedAndUnpositioned("%1${dollar}s and %2${dollar}d"))
        assertFalse(StringResources.mixesPositionedAndUnpositioned("%d and %s"))
        assertFalse(StringResources.mixesPositionedAndUnpositioned("50% off, 100%% sure"))
        // A percent sign and a line separator are not blanks left in passing; a blank filled by the
        // argument before it is not one either.
        assertFalse(StringResources.mixesPositionedAndUnpositioned("%1${dollar}s: %%s"))
        assertFalse(StringResources.mixesPositionedAndUnpositioned("%2${dollar}d (%<x)"))
        assertFalse(StringResources.mixesPositionedAndUnpositioned("%1${dollar}s%n"))
        assertTrue(StringResources.mixesPositionedAndUnpositioned("%1${dollar}s: %s"))
        assertTrue(StringResources.mixesPositionedAndUnpositioned("%1${dollar}s%n%d"))
    }

    @Test
    fun `a string keeps its blanks, place for place, in every language`() {
        val problems = (directories.keys - "").flatMap { language ->
            StringResources.read(directories.getValue(language)).flatMap { (name, entry) -> translationProblems(name, default.getValue(name), entry, language) }
        }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") }
    }

    @Test
    fun `an array has an item where the default has one, and a plural the forms its language needs`() {
        val array = ResourceEntry("array", ResourceEntry.Kind.ARRAY, true, mapOf("0" to "Static", "1" to "About %1${'$'}s"))
        assertEquals(emptyList<String>(), translationProblems("array", array, array.copy(texts = mapOf("0" to "静态", "1" to "关于 %1${'$'}s")), "zh"))
        assertEquals(
            listOf("zh/«array» has [0] where the default has [0, 1]"),
            translationProblems("array", array, array.copy(texts = mapOf("0" to "静态")), "zh"),
        )
        val plural = ResourceEntry("count", ResourceEntry.Kind.PLURAL, true, mapOf("one" to "%d item", "other" to "%d items"))
        assertEquals(emptyList<String>(), translationProblems("count", plural, plural.copy(texts = mapOf("other" to "%d 件事")), "zh"))
        assertEquals(
            listOf("zh/«count» [other] leaves {1=[s]}, the default leaves {1=[d]}: «%s 件事»"),
            translationProblems("count", plural, plural.copy(texts = mapOf("one" to "%d 件事", "other" to "%s 件事")), "zh"),
        )
    }

    /**
     * What is wrong with one entry of a language beside the default's: an array without an item for each of the
     * default's, an item or a form that leaves other blanks. A plural may have other forms — Chinese has no `one`.
     */
    private fun translationProblems(name: String, original: ResourceEntry, entry: ResourceEntry, language: String): List<String> {
        val problems = ArrayList<String>()
        if (entry.kind == ResourceEntry.Kind.ARRAY && entry.texts.keys != original.texts.keys) {
            problems += "$language/«$name» has ${entry.texts.keys.sorted()} where the default has ${original.texts.keys.sorted()}"
        }
        val wanted = original.texts.mapValues { (_, text) -> StringResources.formatArguments(text) }
        for ((form, text) in entry.texts) {
            val arguments = StringResources.formatArguments(text)
            val blanks = wanted[form] ?: wanted.values.first()
            if (arguments != blanks) {
                problems += "$language/«$name»${if (form.isNotEmpty()) " [$form]" else ""} leaves $arguments, the default leaves $blanks: «$text»"
            }
        }
        return problems
    }

    @Test
    fun `every plural can be said in every language`() {
        for (language in directories.keys) {
            for ((name, entry) in StringResources.read(directories.getValue(language))) {
                if (entry.kind != ResourceEntry.Kind.PLURAL) continue
                assertTrue(entry.texts.containsKey("other")) { "$language/«$name» has no «other»: every language needs it" }
                if (language == "") {
                    assertTrue(entry.texts.containsKey("one")) { "values/«$name»: English separates one from the rest" }
                }
            }
        }
    }

    @Test
    fun `names are lower snake case`() {
        for (language in directories.keys) {
            for (name in StringResources.read(directories.getValue(language)).keys) {
                assertTrue(this.name.matches(name)) { "$language/«$name»: lower snake case, like conversation_back_to_list" }
            }
        }
    }

    @Test
    fun `the app declares exactly the languages it carries`() {
        val manifest = readText(RepoRoot.path.resolve("app/src/main/AndroidManifest.xml"))
        assertTrue("android:localeConfig=\"@xml/locales_config\"" in manifest) { "the application does not declare its locale config" }
        val config = readText(RepoRoot.path.resolve("app/src/main/res/xml/locales_config.xml"))
        val declared = declaredLocale.findAll(config).map { written(it.groupValues[1]) }.toSet()
        val carried = directories.keys.map { written(it.ifEmpty { "en" }) }.toSet()
        assertEquals(carried, declared, "locales_config.xml against the values directories")
    }

    @Test
    fun `a language is told by its script too`() {
        // Simplified Chinese, however it is written; and what is not offered here.
        assertEquals("zh-Hans", written("zh"))
        assertEquals("zh-Hans", written("zh-CN"))
        assertEquals("zh-Hans", written("zh-Hans"))
        assertEquals("zh-Hans", written("zh-SG"))
        assertEquals("zh-Hant", written("zh-Hant"))
        assertEquals("zh-Hant", written("zh-TW"))
        assertEquals("en", written("en"))
        assertEquals("en", written("en-US"))
        assertTrue(written("zh-Hant") != written("zh-CN"), "Traditional Chinese is not the Chinese this app carries")
    }

    /**
     * A language as its speakers write it and its script: `zh`, `zh-CN` and `zh-Hans` are the Simplified Chinese of
     * `values-zh`; `zh-Hant` and `zh-TW` are not. Other languages are told by their name alone.
     */
    private fun written(tag: String): String {
        val parts = tag.split('-')
        val language = parts.first().lowercase()
        val region = parts.firstOrNull { it.length == 2 && it.all(Char::isUpperCase) }
        val script = parts.firstOrNull { it.length == 4 && it[0].isUpperCase() }
            ?: when {
                language == "zh" && region in setOf("TW", "HK", "MO") -> "Hant"
                language == "zh" -> "Hans"
                else -> ""
            }
        return if (script.isEmpty()) language else "$language-$script"
    }

    @Test
    fun `a language's directory is its catalog — a directory with more is one configuration of it`() {
        assertEquals("", StringResources.languageTag("values"))
        assertEquals("zh", StringResources.languageTag("values-zh"))
        assertEquals("zh-CN", StringResources.languageTag("values-zh-rCN"))
        assertEquals("zh-Hans", StringResources.languageTag("values-b+zh+Hans"))
        // Not about language, or the language in one configuration only: never read as its catalog.
        assertNull(StringResources.languageTag("res"))
        assertNull(StringResources.languageTag("values-night"))
        assertNull(StringResources.languageTag("values-zh-night"))
        assertNull(StringResources.languageTag("values-zh-v21"))
        assertNull(StringResources.languageTag("values-en-rUS-w600dp"))
        assertNull(StringResources.languageTag("values-sw600dp"))
        assertNull(StringResources.languageTag("values-b+zh+Hans-v21"))
        // Of the directories that are a catalog, one for each language.
        assertEquals("", StringResources.directories(RepoRoot.path.resolve("app/src/main/res")).keys.single { it.isEmpty() })
    }

    @Test
    fun `two directories for one language are a mistake, whichever the file system lists first`() {
        val res = Files.createTempDirectory("values").toFile()
        try {
            for (name in listOf("values", "values-zh", "values-zh-rCN", "values-b+zh+CN")) File(res, name).mkdir()
            val error = runCatching { StringResources.directories(res.toPath()) }.exceptionOrNull()
            assertTrue(error is IllegalStateException && error.message.orEmpty().contains("zh-CN")) { "two directories say zh-CN, and nothing was said: $error" }
        } finally {
            res.deleteRecursively()
        }
    }
}
