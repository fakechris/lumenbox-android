package com.lumenopen.lumenbox.app.words

import androidx.annotation.StringRes
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.i18n.RepoRoot
import com.lumenopen.lumenbox.app.i18n.StringResources
import com.lumenopen.lumenbox.conversation.ActivitySegment
import com.lumenopen.lumenbox.conversation.ConversationBoardProblem
import com.lumenopen.lumenbox.conversation.LightManagementProblem
import com.lumenopen.lumenbox.conversation.StarterTemplateId
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Every reason of the conversation area's enums and every starter template the core keeps has its
 * word in the default language and in Simplified Chinese (`INV-2764`). That the mapping covers
 * every kind is the exhaustive `when` in `ConversationWords.kt` and `StarterTemplateWords.kt`:
 * a kind without a branch there does not compile.
 */
class ConversationWordsTest {
    private val res: Path = RepoRoot.path.resolve("app/src/main/res")
    private val english = StringResources.read(res.resolve("values"))
    private val chinese = StringResources.read(res.resolve("values-zh"))

    /** Each generated `R.string` field's id, by its resource name. */
    private val namesById: Map<Int, String> =
        R.string::class.java.declaredFields.associate { field -> field.getInt(null) to field.name }

    private fun assertPresent(@StringRes id: Int) {
        val key = namesById.getValue(id)
        assertTrue(english.containsKey(key), "values/ is missing «$key»")
        assertTrue(chinese.containsKey(key), "values-zh is missing «$key»")
    }

    @Test
    fun `every refusal of the conversation, board and light-management coordinators has its words`() {
        for (reason in ConversationBoardProblem.entries) assertPresent(reason.res())
        for (reason in LightManagementProblem.entries) assertPresent(reason.res(argument = null).first)
    }

    @Test
    fun `a sentence is given exactly as many details as it has blanks, in both languages`() {
        // A blank given nothing stays `%1$s` on the screen or throws; a detail with no blank is dropped unseen.
        val blanks = { id: Int ->
            listOf(english, chinese).map { StringResources.formatArguments(it.getValue(namesById.getValue(id)).texts.getValue("")).size }
        }
        for (reason in LightManagementProblem.entries) {
            val (id, args) = reason.res(argument = "the-argument")
            assertEquals(blanks(id), listOf(args.size, args.size), "${reason.name}: its blanks in English and in Chinese, then the details it is given")
        }
        // The reasons that carry no detail name sentences without blanks.
        for (reason in ConversationBoardProblem.entries) assertEquals(listOf(0, 0), blanks(reason.res()), reason.name)
    }

    @Test
    fun `every starter template the core keeps has its words`() {
        for (id in StarterTemplateId.entries) {
            assertPresent(id.titleRes())
            assertPresent(id.summaryRes())
            assertPresent(id.promptRes())
            assertPresent(id.categoryRes())
        }
    }

    @Test
    fun `every activity segment kind has its words`() {
        for (key in listOf(
            "conversation_segment_thinking",
            "conversation_segment_thought_for",
            "conversation_segment_thought_done",
            "conversation_segment_tool_running",
            "conversation_segment_tools_awaiting_approval",
            "conversation_segment_tools_ran",
            "conversation_segment_tools_ran_failed",
        )) {
            assertTrue(english.containsKey(key), "values/ is missing «$key»")
            assertTrue(chinese.containsKey(key), "values-zh is missing «$key»")
        }
    }
}
