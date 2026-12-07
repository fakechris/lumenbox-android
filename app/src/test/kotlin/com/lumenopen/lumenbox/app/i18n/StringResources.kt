package com.lumenopen.lumenbox.app.i18n

import org.w3c.dom.Element
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory

/** One entry of a `values` directory — a string, a plural or a string array — and what it says. */
data class ResourceEntry(
    val name: String,
    val kind: Kind,
    val translatable: Boolean,
    /** A string: its one text. A plural: by quantity. An array: by position, "0", "1", … */
    val texts: Map<String, String>,
) {
    enum class Kind { STRING, PLURAL, ARRAY }
}

/** The string resources as files, read without Android: what the gates look at (`INV-2764`). */
object StringResources {
    private val LANGUAGE = Regex("^[a-z]{2,3}$")
    private val LANGUAGE_REGION = Regex("^([a-z]{2,3})-r([A-Z]{2})$")
    private val BCP47 = Regex("^b\\+([a-z]{2,3})(\\+[A-Za-z]{4})?(?:\\+([A-Za-z]{2}|\\d{3}))?$")
    /**
     * A blank to fill, as `java.util.Formatter` writes it: `%`, a position (a number and `$`, or the flag
     * `<` for the argument before it), flags, a width, a precision, the conversion — `%1$s`, `%,d`,
     * `%08d`, `%1$.2f`, `%2$d (%<x)`. The space is not taken for a flag: in `50% off` it is words.
     */
    private val BLANK = Regex("%(?:(\\d+)\\$)?([-#+0,(<]*)(?:\\d+)?(?:\\.\\d+)?([a-zA-Z])")

    /**
     * Every language's catalog — its `values…` directory by language tag, `""` for the default — and nothing else:
     * not a directory that is not about language, and not one that is a language in a single configuration
     * (`values-zh-night`), which overrides the catalog for that configuration and is not the catalog. One directory
     * for a language; two that say the same tag are a mistake, whichever the file system lists first.
     */
    fun directories(res: Path): Map<String, Path> {
        val found = LinkedHashMap<String, Path>()
        Files.list(res).use { listed ->
            for (dir in listed.iterator()) {
                val tag = if (Files.isDirectory(dir)) languageTag(dir.fileName.toString()) else null
                if (tag != null) {
                    val other = found.put(tag, dir)
                    check(other == null) { "two directories are the ${tag.ifEmpty { "default" }} catalog: ${other?.fileName} and ${dir.fileName}" }
                }
            }
        }
        return found
    }

    /**
     * Every directory that says a language, with the language it says — its catalog and each configuration that
     * overrides it: `values-zh`, `values-zh-night` and `values-b+zh+Hans-v21` are all Chinese. What a person reads
     * in one configuration is read by the same rules as what they read in the catalog, so the words in it are
     * looked at too. `""` for `values`; a directory that says no language (`values-night`, `values-sw600dp`) is not
     * listed.
     */
    fun sayingALanguage(res: Path): List<Pair<String, Path>> = Files.list(res).use { listed ->
        listed.iterator().asSequence()
            .filter { Files.isDirectory(it) }
            .map { it.fileName.toString() to it }
            .mapNotNull { (name, directory) -> languageOf(name).first?.let { it to directory } }
            .toList()
    }

    /**
     * The language a `values…` directory is the catalog of: `""` for `values`, `"zh"` for `values-zh`,
     * `"zh-CN"` for `values-zh-rCN`, `"zh-Hans"` for `values-b+zh+Hans`. Null where the name says nothing
     * about language (`values-night`, `values-sw600dp`, …), and where the language is only part of the name
     * (`values-zh-night`, `values-en-rUS-w600dp`, `values-b+zh+Hans-v21`): that directory is one configuration
     * of the language, not its catalog.
     */
    fun languageTag(directoryName: String): String? = languageOf(directoryName).let { (language, catalog) -> if (catalog) language else null }

    /**
     * What a `values…` directory name says: the language (`""` for the default), and whether it says only that —
     * then the directory is the language's catalog — or more, which names one configuration of the language.
     */
    private fun languageOf(directoryName: String): Pair<String?, Boolean> {
        if (directoryName == "values") return "" to true
        if (!directoryName.startsWith("values-")) return null to false
        val qualifiers = directoryName.removePrefix("values-").split('-')
        val first = qualifiers.first()
        return when {
            first.startsWith("b+") -> {
                val match = BCP47.matchEntire(first) ?: return null to false
                val language = listOfNotNull(
                    match.groupValues[1],
                    match.groupValues[2].takeIf { it.isNotEmpty() }?.let { it.removePrefix("+") },
                    match.groupValues[3].takeIf { it.isNotEmpty() },
                ).joinToString("-")
                language to (qualifiers.size == 1)
            }
            LANGUAGE.matches(first) -> {
                val region = qualifiers.getOrNull(1)?.let { LANGUAGE_REGION.matchEntire("$first-$it") }
                // The language and its region are a catalog; anything more names one configuration of it.
                val catalog = qualifiers.size <= if (region != null) 2 else 1
                (if (region != null) "${region.groupValues[1]}-${region.groupValues[2]}" else first) to catalog
            }
            else -> null to false
        }
    }

    fun read(directory: Path): Map<String, ResourceEntry> {
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        factory.isExpandEntityReferences = false
        val entries = LinkedHashMap<String, ResourceEntry>()
        for (file in filesIn(directory, ".xml")) {
            val document = factory.newDocumentBuilder().parse(file.toFile())
            val resources = document.documentElement
            check(resources.tagName == "resources") { "${file.fileName} is not a resources file" }
            val children = resources.childNodes
            for (index in 0 until children.length) {
                val element = children.item(index) as? Element ?: continue
                val name = element.getAttribute("name")
                val translatable = element.getAttribute("translatable") != "false"
                val entry = when (element.tagName) {
                    "string" -> ResourceEntry(name, ResourceEntry.Kind.STRING, translatable, mapOf("" to element.textContent))
                    "plurals" -> ResourceEntry(
                        name, ResourceEntry.Kind.PLURAL, translatable,
                        element.children("item").associate { it.getAttribute("quantity") to it.textContent },
                    )
                    "string-array" -> ResourceEntry(
                        name, ResourceEntry.Kind.ARRAY, translatable,
                        element.children("item").mapIndexed { i, item -> i.toString() to item.textContent }.toMap(),
                    )
                    else -> continue
                }
                check(entries.put(name, entry) == null) { "${directory.fileName}/${file.fileName}: «${name}» is declared twice" }
            }
        }
        return entries
    }

    /**
     * The blanks a string leaves to be filled, by position: `%1$s` is `1 to s`, an unpositioned `%d` takes the
     * next place, `%<d` is filled by the argument before it, and a position used twice keeps both of its
     * blanks. `%%` is a percent sign, not a blank.
     */
    fun formatArguments(text: String): Map<Int, Set<Char>> {
        val blanks = LinkedHashMap<Int, MutableSet<Char>>()
        var next = 1
        var before = 0
        for (blank in blanksIn(text)) {
            val position = blank.numbered ?: if (blank.previous) before else next++
            blanks.getOrPut(position) { linkedSetOf() } += blank.conversion
            before = position
        }
        return blanks
    }

    /** Whether a string names some of its blanks by position and leaves others in passing (`%1$s … %d`): there is no telling which is which. */
    fun mixesPositionedAndUnpositioned(text: String): Boolean {
        val blanks = blanksIn(text)
        return blanks.any { it.numbered != null } && blanks.any { it.numbered == null && !it.previous }
    }

    /** One blank of a string: its conversion, and which argument fills it — the one numbered so, the next one, or the one before. */
    private data class Blank(val conversion: Char, val numbered: Int?, val previous: Boolean)

    /**
     * The blanks of a string in their order, read on from one to the next as `java.util.Formatter` reads
     * them: `%%` is a percent sign and `%n` a line separator — neither is a blank, and the letter after
     * either is a letter again.
     */
    private fun blanksIn(text: String): List<Blank> {
        val out = ArrayList<Blank>()
        var i = 0
        while (i < text.length) {
            if (text[i] != '%') { i++; continue }
            if (text.startsWith("%%", i)) { i += 2; continue }
            val match = BLANK.matchAt(text, i)
            if (match == null) { i++; continue }
            val position = match.groupValues[1]
            val flags = match.groupValues[2]
            val conversion = match.groupValues[3][0]
            i = match.range.last + 1
            if (conversion == 'n') continue
            out += Blank(conversion, position.toIntOrNull(), position.isEmpty() && '<' in flags)
        }
        return out
    }

    private fun Element.children(tag: String): List<Element> {
        val out = ArrayList<Element>()
        for (index in 0 until childNodes.length) {
            (childNodes.item(index) as? Element)?.takeIf { it.tagName == tag }?.let(out::add)
        }
        return out
    }
}
