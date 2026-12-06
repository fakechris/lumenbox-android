package com.lumenopen.lumenbox.app.i18n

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
        for ((word, sentences) in oneRightUse) {
            val saying = every.filter { (_, sentence) -> sentence.contains(word) }
            val wrong = saying.filter { (_, sentence) -> sentences.none(sentence::contains) }
            for ((name, sentence) in wrong) problems += "«$name» says «$word» where it is not the one right use: $sentence"
        }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") }
    }
}
