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
    private val ARGUMENT = Regex("%(?:(\\d+)\\$)?([a-zA-Z])")

    /** Every `values*` directory by its language tag — `""` for the default — skipping the ones that are not about language. */
    fun directories(res: Path): Map<String, Path> {
        val found = LinkedHashMap<String, Path>()
        Files.list(res).use { listed ->
            for (dir in listed.iterator()) {
                val tag = if (Files.isDirectory(dir)) languageTag(dir.fileName.toString()) else null
                if (tag != null) found[tag] = dir
            }
        }
        return found
    }

    /**
     * The language a `values…` directory name stands for: `""` for `values`, `"zh"` for `values-zh`,
     * `"zh-CN"` for `values-zh-rCN`, `"zh-Hans"` for `values-b+zh+Hans`. Null where the name says nothing
     * about language (`values-night`, `values-sw600dp`, …).
     */
    fun languageTag(directoryName: String): String? {
        if (directoryName == "values") return ""
        if (!directoryName.startsWith("values-")) return null
        val qualifiers = directoryName.removePrefix("values-").split('-')
        val first = qualifiers.first()
        when {
            first.startsWith("b+") -> {
                val match = BCP47.matchEntire(first) ?: return null
                return listOfNotNull(match.groupValues[1], match.groupValues[2].takeIf { it.isNotEmpty() }?.let { it.removePrefix("+") }, match.groupValues[3].takeIf { it.isNotEmpty() }).joinToString("-")
            }
            LANGUAGE.matches(first) -> {
                val region = qualifiers.getOrNull(1)?.let { LANGUAGE_REGION.matchEntire("$first-$it") }
                return if (region != null) "${region.groupValues[1]}-${region.groupValues[2]}" else first
            }
            else -> return null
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
     * The format arguments of a string, by position: `%1$s` is `1 to 's'`, an unpositioned `%d` takes the next
     * place. `%%` is a percent sign, not an argument.
     */
    fun formatArguments(text: String): Map<Int, Char> {
        val arguments = LinkedHashMap<Int, Char>()
        var next = 1
        var i = 0
        while (i < text.length) {
            if (text[i] != '%') { i++; continue }
            if (i + 1 < text.length && text[i + 1] == '%') { i += 2; continue }
            val match = ARGUMENT.matchAt(text, i)
            if (match == null) { i++; continue }
            val positioned = match.groupValues[1].toIntOrNull()
            arguments[positioned ?: next] = match.groupValues[2][0]
            if (positioned == null) next++
            i = match.range.last + 1
        }
        return arguments
    }

    private fun Element.children(tag: String): List<Element> {
        val out = ArrayList<Element>()
        for (index in 0 until childNodes.length) {
            (childNodes.item(index) as? Element)?.takeIf { it.tagName == tag }?.let(out::add)
        }
        return out
    }
}
