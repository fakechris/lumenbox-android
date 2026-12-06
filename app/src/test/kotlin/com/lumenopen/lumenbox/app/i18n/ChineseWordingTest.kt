package com.lumenopen.lumenbox.app.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * What the Chinese calls a thing (`INV-2764`): one concept, one word, as `docs/glossary.md` keeps it in the
 * main repository and as the Mac's pages read. The words are read from the Chinese resources; what each
 * screen does with them is not run here.
 */
class ChineseWordingTest {
    private val res: Path = RepoRoot.path.resolve("app/src/main/res")
    private val chinese = StringResources.directories(res).filterKeys { it.startsWith("zh") }

    /** Retired synonyms (`docs/glossary.md`) and this app's own words for what M8 renames: nowhere in Chinese. */
    private val retired = listOf(
        "机器人", "电脑", "盒子", "沙箱", "箱子", "工作机", "小队", "宿主", "一道门", "subagent", "Subagent",
        "agent", "Agent", "你的 Mac", "本机", "待决", "去 Mac 处理", "运行态",
    )

    /** A word with one right use, and every sentence it may be in. */
    private val oneRightUse = mapOf(
        "成员" to listOf("成员身份", "成员资格"),
        "批准" to listOf("等你批准", "等待管理员批准"),
        "会话" to listOf("会话内"),
    )

    /** Every Chinese sentence: the key and the sentence. */
    private fun sentences(): List<Pair<String, String>> = chinese.values.flatMap { directory ->
        StringResources.read(directory).flatMap { (name, entry) -> entry.texts.values.map { name to it } }
    }

    @Test
    fun `no retired word is in the Chinese`() {
        val problems = ArrayList<String>()
        val every = sentences()
        assertTrue(every.size > 40, "the Chinese resources were read")
        for ((name, sentence) in every) {
            for (word in retired.filter(sentence::contains)) problems += "«$name» says «$word»: $sentence"
        }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") }
    }

    @Test
    fun `a word with one right use is used only there`() {
        val problems = ArrayList<String>()
        val every = sentences()
        for ((word, rightUses) in oneRightUse) {
            for ((name, sentence) in wrongUses(word, rightUses, every)) {
                problems += "«$name» says «$word» where it is not the one right use: $sentence"
            }
        }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") }
    }

    @Test
    fun `each use of a word is looked at on its own — a sentence may hold the right use and another one beside it`() {
        val every = listOf(
            "a" to "这次会话内都允许",
            "b" to "会话内可打开其他会话",
            "c" to "打开会话",
            "d" to "成员身份和成员资格",
            "e" to "团队成员",
        )
        assertEquals(
            listOf("b" to "会话内可打开其他会话", "c" to "打开会话"),
            wrongUses("会话", oneRightUse.getValue("会话"), every),
        )
        assertEquals(listOf("e" to "团队成员"), wrongUses("成员", oneRightUse.getValue("成员"), every))
        assertEquals(emptyList<Pair<String, String>>(), wrongUses("批准", oneRightUse.getValue("批准"), every))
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
        val problems = sentences().filter { (_, sentence) -> sentence.contains("这里做不了") && !sentence.contains("什么都没有改动") }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") { "«${it.first}»: ${it.second}" } }
    }

    /**
     * The sentences that say the word where it is not its one right use: what is left of each sentence
     * once its right uses are taken out says it still. A sentence is not let go whole for holding one.
     */
    private fun wrongUses(word: String, rightUses: List<String>, every: List<Pair<String, String>>): List<Pair<String, String>> =
        every.filter { (_, sentence) -> rightUses.fold(sentence) { rest, phrase -> rest.replace(phrase, "") }.contains(word) }
}
