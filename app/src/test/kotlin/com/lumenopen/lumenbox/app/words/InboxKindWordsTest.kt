package com.lumenopen.lumenbox.app.words

import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.i18n.RepoRoot
import com.lumenopen.lumenbox.app.i18n.ResourceEntry
import com.lumenopen.lumenbox.app.i18n.StringResources
import com.lumenopen.lumenbox.conversation.WaitKind
import com.lumenopen.lumenbox.conversation.WorkFilter
import com.lumenopen.lumenbox.inbox.InboxGroup
import com.lumenopen.lumenbox.inbox.InboxKind
import com.lumenopen.lumenbox.inbox.WorkResolutionKind
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The words the grouped 「需要你」 list, the task list and the task detail read (`INV-2762`): for
 * each of `InboxKind`, `InboxGroup` and `WaitKind` a sentence in English and in Simplified Chinese
 * alike, none blank, and none of the Chinese saying a retired word (`INV-2764`) — the words test
 * pattern, as `WordsCatalogTest` keeps it for the typed reasons.
 */
class InboxKindWordsTest {
    private val res: Path = RepoRoot.path.resolve("app/src/main/res")
    private val english = StringResources.read(StringResources.directories(res).getValue(""))
    private val chinese = StringResources.read(
        StringResources.directories(res).let { dirs -> dirs["zh"] ?: dirs.entries.first { it.key.startsWith("zh") }.value },
    )

    /** Retired synonyms (`docs/glossary.md`), and the phrases one retired word is right in. */
    private val retired = listOf(
        "机器人", "电脑", "盒子", "沙箱", "箱子", "subagent", "Subagent", "agent", "Agent",
        "你的 Mac", "本机", "待决", "去 Mac 处理", "运行态", "未送达",
    )

    /** 批准 is retired on buttons and card titles; the group title is its one right use. */
    private val retiredOnButtons = "批准"
    private val rightUseOfRetiredOnButtons = "等你批准"

    @Test
    fun `every inbox kind has its verb in both languages`() {
        assertCovered(InboxKind.entries.map { it.name to it.res() })
    }

    @Test
    fun `every inbox group has its title in both languages`() {
        assertCovered(InboxGroup.entries.map { it.name to it.res() })
    }

    @Test
    fun `every wait kind has its words in both languages`() {
        assertCovered(WaitKind.entries.map { it.name to it.res() })
    }

    @Test
    fun `the task list's filter chips have their words in both languages`() {
        assertCovered(WorkFilter.entries.map { it.name to it.res() })
        assertCovered(listOf("all agents" to R.string.task_filter_all_agents))
    }

    @Test
    fun `every decision has its words in both languages`() {
        assertCovered(WorkResolutionKind.entries.map { it.name to it.decideRes() })
        // The inbox row's and the dock's own words for the same decisions.
        assertCovered(
            listOf(
                "inbox count as done" to R.string.inbox_count_as_done,
                "inbox keep open" to R.string.inbox_keep_open,
                "inbox put off" to R.string.inbox_put_off,
                "inbox stop task" to R.string.inbox_stop_task,
                "inbox stop" to R.string.inbox_stop,
            ),
        )
    }

    @Test
    fun `a row button's words for putting aside and for editing exist in both languages`() {
        assertCovered(
            listOf(
                "dismiss" to R.string.inbox_row_dismiss,
                "edit draft" to R.string.inbox_row_edit_draft,
            ),
        )
    }

    @Test
    fun `whoever made a change without leaving a name has a word in both languages`() {
        assertCovered(
            listOf(
                "a person" to R.string.work_detail_history_by_person,
                "an agent" to R.string.work_detail_history_by_agent,
                "the installation itself" to R.string.work_detail_history_by_system,
            ),
        )
    }

    @Test
    fun `none of the Chinese says a retired word`() {
        val covered = InboxKind.entries.map { it.name to it.res() } +
            InboxGroup.entries.map { it.name to it.res() } +
            WaitKind.entries.map { it.name to it.res() } +
            WorkFilter.entries.map { it.name to it.res() } +
            WorkResolutionKind.entries.map { it.name to it.decideRes() }
        val problems = ArrayList<String>()
        for ((name, resId) in covered) {
            val text = chinese[stringName(resId)]?.texts?.getValue("") ?: continue
            for (word in retired) {
                if (text.contains(word)) problems += "«$name» says «$word»: $text"
            }
            val rest = text.replace(rightUseOfRetiredOnButtons, "")
            if (rest.contains(retiredOnButtons)) problems += "«$name» says «$retiredOnButtons»: $text"
        }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") }
    }

    /** Each key resolves to a declared string that both catalogs carry with words in it. */
    private fun assertCovered(covered: List<Pair<String, Int>>) {
        val problems = ArrayList<String>()
        for ((name, resId) in covered) {
            val key = stringName(resId)
            val en = english[key]
            if (en == null) {
                problems += "values/ has no «$key» for $name"
                continue
            }
            if (en.kind != ResourceEntry.Kind.STRING) problems += "«$key» is not a string"
            if (en.texts.getValue("").isBlank()) problems += "values/«$key» is empty"
            val zh = chinese[key]
            if (zh == null) problems += "the Chinese catalog has no «$key» for $name"
            else if (zh.texts.values.any(String::isBlank)) problems += "Chinese «$key» is empty"
        }
        assertTrue(problems.isEmpty()) { problems.joinToString("\n") }
    }

    /** The resource name a generated `R.string` id stands for, read off the class's own fields. */
    private fun stringName(resId: Int): String =
        R.string::class.java.fields.firstOrNull { it.getInt(null) == resId }?.name
            ?: error("no R.string field holds $resId")
}
