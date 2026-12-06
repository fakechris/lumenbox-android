package com.lumenopen.lumenbox.app.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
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
    fun `in the default language a string's blanks are the same in every form of it`() {
        val problems = ArrayList<String>()
        for ((name, entry) in default) {
            val arguments = entry.texts.values.map { StringResources.formatArguments(it) }.distinct()
            if (arguments.size > 1) problems += "values/«$name»: ${entry.texts}"
            val mixed = entry.texts.values.any { StringResources.mixesPositionedAndUnpositioned(it) }
            if (mixed) problems += "values/«$name» mixes positioned and unpositioned arguments"
        }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") }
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
        val problems = ArrayList<String>()
        for (language in directories.keys - "") {
            for ((name, entry) in StringResources.read(directories.getValue(language))) {
                val original = default.getValue(name).texts.mapValues { (_, text) -> StringResources.formatArguments(text) }
                for ((form, text) in entry.texts) {
                    val arguments = StringResources.formatArguments(text)
                    val wanted = original[form] ?: original.values.first()
                    if (arguments != wanted) {
                        problems += "$language/«$name»${if (form.isNotEmpty()) " [$form]" else ""} leaves $arguments, the default leaves $wanted: «$text»"
                    }
                }
            }
        }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") }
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
        val declared = declaredLocale.findAll(config).map { languageOf(it.groupValues[1]) }.toSet()
        val carried = directories.keys.map { languageOf(it.ifEmpty { "en" }) }.toSet()
        assertEquals(carried, declared, "locales_config.xml against the values directories")
    }
}
