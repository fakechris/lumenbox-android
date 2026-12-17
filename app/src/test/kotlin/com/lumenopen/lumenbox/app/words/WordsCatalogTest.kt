package com.lumenopen.lumenbox.app.words

import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.desktop.DesktopWatchProblem
import com.lumenopen.lumenbox.inbox.InboxRefusal
import com.lumenopen.lumenbox.security.StepUpProblem
import com.lumenopen.lumenbox.session.MacSessionProblem
import com.lumenopen.lumenbox.app.i18n.ResourceEntry
import com.lumenopen.lumenbox.app.i18n.StringResources
import java.net.UnknownHostException
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Every typed reason of the inbox, step-up, desktop-watch and personal-Mac areas has a sentence in
 * the resources, in English and in Simplified Chinese alike (`INV-2764`): core gives the kind, the
 * app gives the words — one key per reason, resolved through the same mapping the UI reads. A
 * desktop watch that failed also has the next step, in both languages (`INV-2585`).
 */
class WordsCatalogTest {
    private val res: Path = com.lumenopen.lumenbox.app.i18n.RepoRoot.path.resolve("app/src/main/res")
    private val english = StringResources.read(StringResources.directories(res).getValue(""))
    private val chinese = StringResources.directories(res)
        .filterKeys { it.startsWith("zh") }
        .values.map(StringResources::read)

    @Test
    fun `every inbox refusal has its sentence in both languages`() {
        assertCovered(InboxRefusal.entries) { it.res() }
    }

    @Test
    fun `every step-up problem has its sentence in both languages`() {
        assertCovered(StepUpProblem.entries) { it.res() }
    }

    @Test
    fun `draft decision failures use actionable app resources instead of the host message`() {
        fun refusal(status: Int, code: String) = ApiEnvelopeException(status, ApiErrorEnvelope(code, "host detail"))
        val cases = listOf(
            refusal(404, "api-not-found") to R.string.inbox_draft_already_handled,
            refusal(404, "other") to R.string.inbox_draft_decision_failed,
            refusal(400, "inbox-answer-invalid") to R.string.inbox_draft_decision_invalid,
            refusal(403, "step-up-invalid") to R.string.inbox_draft_device_verification_failed,
            UnknownHostException() to R.string.inbox_draft_connection_failed,
        )
        cases.forEach { (failure, resource) -> assertEquals(resource, draftDecisionFailureRes(failure)) }
        assertEquals(R.string.inbox_draft_device_verification_failed, stepUpEnvelopeFailureResOrNull(refusal(403, "step-up-invalid")))
        assertEquals(R.string.inbox_draft_device_verification_failed, stepUpEnvelopeFailureResOrNull(refusal(403, "step-up-required")))
        assertEquals(null, stepUpEnvelopeFailureResOrNull(refusal(403, "api-role-needed")))
    }

    @Test
    fun `every desktop watch problem has its sentence in both languages`() {
        assertCovered(DesktopWatchProblem.entries) { it.res() }
    }

    @Test
    fun `every desktop watch that failed has its next step in both languages, and only those do`() {
        assertCovered(DesktopWatchProblem.entries.filter { it.failed }) { it.nextStepRes()!! }

        val stoppedOrPutAway = DesktopWatchProblem.entries.filterNot { it.failed }
        assertEquals(emptyList<String>(), stoppedOrPutAway.filter { it.nextStepRes() != null }.map { it.name }, "nothing failed: no next step")
    }

    @Test
    fun `a desktop watch that was stopped or put away is not a failure`() {
        assertEquals(
            listOf("STOPPED_BY_USER", "RELEASED_BACKGROUND", "RELEASED_ON_PAGE_LEAVE"),
            DesktopWatchProblem.entries.filterNot { it.failed }.map { it.name },
            "everything else failed, and is offered the next step",
        )
    }

    @Test
    fun `every personal Mac session problem has its sentence in both languages`() {
        assertCovered(MacSessionProblem.entries) { it.res() }
    }

    /** Each reason resolves to a declared string that every language's catalog carries with words in it. */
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

    /** The resource name a generated `R.string` id stands for, read off the class's own fields. */
    private fun stringName(resId: Int): String =
        R.string::class.java.fields.firstOrNull { it.getInt(null) == resId }?.name
            ?: error("no R.string field holds $resId")
}
