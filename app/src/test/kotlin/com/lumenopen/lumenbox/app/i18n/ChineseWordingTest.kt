package com.lumenopen.lumenbox.app.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * What the Chinese calls a thing (`INV-2764`): one concept, one word, as `docs/glossary.md` keeps it in the
 * main repository and as the Mac's pages read. The words are read from every Chinese resources directory — the
 * catalog and a configuration that overrides it, such as night mode; what each screen does with them is not run
 * here.
 */
class ChineseWordingTest {
    private val res: Path = RepoRoot.path.resolve("app/src/main/res")

    /** Retired synonyms (`docs/glossary.md`) and this app's own words for what M8 renames: nowhere in Chinese. */
    private val retired = listOf(
        "机器人", "电脑", "盒子", "沙箱", "箱子", "工作机", "小队", "宿主", "一道门", "subagent", "Subagent",
        "agent", "Agent", "你的 Mac", "本机", "待决", "去 Mac 处理", "运行态", "未送达",
    )

    /** A word with one right use, and every sentence it may be in. */
    private val oneRightUse = mapOf(
        "成员" to listOf("成员身份", "成员资格"),
        "批准" to listOf("等你批准", "等待管理员批准"),
        "会话" to listOf("会话内"),
    )

    /** A sentence and where it stands: the directory, the key, the sentence. */
    private data class Sentence(val directory: String, val name: String, val text: String) {
        val where: String get() = "$directory/«$name»"
    }

    /** Every Chinese sentence of a `res` directory: the catalog's and every configuration's that overrides it. */
    private fun chineseSentences(res: Path): List<Sentence> = StringResources.sayingALanguage(res)
        .filter { (language, _) -> language.startsWith("zh") }
        .flatMap { (_, directory) ->
            val where = directory.fileName.toString()
            StringResources.read(directory).flatMap { (name, entry) -> entry.texts.values.map { Sentence(where, name, it) } }
        }

    /** The sentences that say a retired word, one line for each. */
    private fun retiredWords(every: List<Sentence>): List<String> =
        every.flatMap { sentence -> retired.filter(sentence.text::contains).map { "${sentence.where} says «$it»: ${sentence.text}" } }

    @Test
    fun `no retired word is in the Chinese`() {
        val every = chineseSentences(res)
        assertTrue(every.size > 40, "the Chinese resources were read")
        assertEquals(emptyList<String>(), retiredWords(every))
    }

    /** The tabs, as the Mac and the iPhone call them; 「需要你」 is a tab of its own on this phone. */
    private val tabs = listOf("shell_tab_conversations", "shell_tab_needs_you", "shell_tab_matters", "shell_tab_me")

    @Test
    fun `the tabs are called by the product's words`() {
        val english = StringResources.read(res.resolve("values"))
        val chinese = StringResources.read(res.resolve("values-zh"))
        val word = { catalog: Map<String, ResourceEntry>, name: String -> catalog.getValue(name).texts.getValue("") }
        assertEquals(listOf("Conversations", "Needs you", "Matters", "Me"), tabs.map { word(english, it) })
        assertEquals(listOf("对话", "需要你", "事", "我"), tabs.map { word(chinese, it) })
    }

    @Test
    fun `what cannot be done here says so, and that nothing was changed`() {
        // Not "go and handle it": the sentence says what came up, and that nothing changed.
        val problems = chineseSentences(res)
            .filter { it.text.contains("这里做不了") && !it.text.contains("什么都没有改动") }
            .map { "${it.where}: ${it.text}" }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") }
    }

    @Test
    fun `the Chinese of a configuration is read too — a retired word is retired in night mode as well`() {
        val made = Files.createTempDirectory("res").toFile()
        try {
            fun catalog(dir: String, vararg entries: Pair<String, String>) {
                File(made, dir).mkdirs()
                File(made, "$dir/strings.xml").writeText(
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?><resources>" +
                        entries.joinToString("") { (name, text) -> "<string name=\"$name\">$text</string>" } +
                        "</resources>",
                )
            }
            catalog("values-zh", "a" to "智能体", "b" to "这台手机")
            catalog("values-zh-night", "c" to "机器人")
            catalog("values-b+zh+Hans-v21", "d" to "这台手机")
            catalog("values-zh-rTW", "e" to "沙箱")
            // Not about a language: the default's night mode, another language, and not a values directory.
            catalog("values-night", "f" to "机器人")
            catalog("values-en", "g" to "Robot")
            catalog("layout", "h" to "机器人")

            assertEquals(
                listOf(
                    "values-b+zh+Hans-v21" to "zh-Hans", "values-en" to "en", "values-zh" to "zh", "values-zh-night" to "zh",
                    "values-zh-rTW" to "zh-TW",
                ),
                StringResources.sayingALanguage(made.toPath())
                    .map { (language, directory) -> directory.fileName.toString() to language }
                    .sortedBy { it.first },
            )
            assertEquals(
                listOf("values-zh-night/«c» says «机器人»: 机器人", "values-zh-rTW/«e» says «沙箱»: 沙箱"),
                retiredWords(chineseSentences(made.toPath())).sorted(),
            )
        } finally {
            made.deleteRecursively()
        }
    }

    @Test
    fun `a word with one right use is used only there`() {
        val problems = ArrayList<String>()
        val every = chineseSentences(res)
        for ((word, rightUses) in oneRightUse) {
            for (sentence in wrongUses(word, rightUses, every)) {
                problems += "${sentence.where} says «$word» where it is not the one right use: ${sentence.text}"
            }
        }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") }
    }

    @Test
    fun `each use of a word is looked at on its own — a sentence may hold the right use and another one beside it`() {
        val every = listOf(
            Sentence("", "a", "这次会话内都允许"),
            Sentence("", "b", "会话内可打开其他会话"),
            Sentence("", "c", "打开会话"),
            Sentence("", "d", "成员身份和成员资格"),
            Sentence("", "e", "团队成员"),
        )
        assertEquals(
            listOf("会话内可打开其他会话", "打开会话"),
            wrongUses("会话", oneRightUse.getValue("会话"), every).map { it.text },
        )
        assertEquals(listOf("团队成员"), wrongUses("成员", oneRightUse.getValue("成员"), every).map { it.text })
        assertEquals(emptyList<Sentence>(), wrongUses("批准", oneRightUse.getValue("批准"), every))
    }

    /**
     * The sentences that say the word where it is not its one right use: what is left of each sentence
     * once its right uses are taken out says it still. A sentence is not let go whole for holding one.
     */
    private fun wrongUses(word: String, rightUses: List<String>, every: List<Sentence>): List<Sentence> =
        every.filter { sentence -> rightUses.fold(sentence.text) { rest, phrase -> rest.replace(phrase, "") }.contains(word) }
}
