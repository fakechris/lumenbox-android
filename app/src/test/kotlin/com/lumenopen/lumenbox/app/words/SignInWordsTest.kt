package com.lumenopen.lumenbox.app.words

import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.i18n.RepoRoot
import com.lumenopen.lumenbox.app.i18n.ResourceEntry
import com.lumenopen.lumenbox.app.i18n.StringResources
import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.session.OrganisationPairingError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * Every sign-in reason core names has its sentence here, in the default language and in Chinese
 * (`INV-2764`). That the mapping covers the whole enum the compiler checks (`when` without an
 * `else`); this test checks the resources it names exist in both catalogs.
 */
class SignInWordsTest {
    private val res: Path = RepoRoot.path.resolve("app/src/main/res")
    private val english = StringResources.read(res.resolve("values"))
    private val chinese = StringResources.read(res.resolve("values-zh"))

    /** Each `R.string` name read back from the compiled class: the name by its id. */
    private val nameById: Map<Int, String> =
        R.string::class.java.fields.associate { it.getInt(null) to it.name }

    @Test
    fun `every sign-in reason has a sentence in the default language and in Chinese`() {
        for (problem in AuthProblem.entries) {
            val (id, _) = problem.res(argument = null, httpStatus = null)
            val name = nameById[id] ?: error("${problem.name} maps to no resource this app declares")
            assertNotNull(english[name], "${problem.name} has no English sentence ($name)")
            assertNotNull(chinese[name], "${problem.name} has no Chinese sentence ($name)")
        }
    }

    @Test
    fun `every reason a scanned sign-in code fails has a sentence in both languages`() {
        for (problem in OrganisationPairingError.entries) {
            val name = nameById[problem.res()] ?: error("${problem.name} maps to no resource this app declares")
            assertNotNull(english[name], "${problem.name} has no English sentence ($name)")
            assertNotNull(chinese[name], "${problem.name} has no Chinese sentence ($name)")
        }
    }

    @Test
    fun `the vendors' names and the asked-to-join words are there too`() {
        for (name in listOf("sign_in_provider_dingtalk", "sign_in_provider_feishu", "sign_in_asked_to_join_default")) {
            assertNotNull(english[name], "$name has no English sentence")
            assertNotNull(chinese[name], "$name has no Chinese sentence")
        }
    }

    @Test
    fun `a sentence is given exactly as many details as it has blanks, in both languages`() {
        // A blank given nothing stays `%1$s` on the screen or throws; a detail with no blank is dropped unseen.
        for (problem in AuthProblem.entries) {
            val (id, args) = problem.res(argument = "the-address", httpStatus = 599)
            assertEquals(
                listOf(english, chinese).map { blanks(it.getValue(nameById.getValue(id))) },
                listOf(args.size, args.size),
                "${problem.name}: its blanks in English and in Chinese, then the details it is given",
            )
        }
    }

    @Test
    fun `the details a sentence is given are the reason's own`() {
        val given = { problem: AuthProblem -> problem.res("the-address", 599).second.toList() }
        // The address someone typed and the mode the server is in, never the callback.
        assertEquals(
            setOf(AuthProblem.MALFORMED_SERVER_ADDRESS, AuthProblem.NOT_ORGANISATION_SERVER),
            AuthProblem.entries.filter { "the-address" in given(it) }.toSet(),
        )
        // The status the server answered.
        assertEquals(
            setOf(AuthProblem.REQUEST_FAILED_HTTP, AuthProblem.REFRESH_DENIED_HTTP, AuthProblem.REFRESH_FAILED_HTTP),
            AuthProblem.entries.filter { 599 in given(it) }.toSet(),
        )
    }

    /** How many blanks a sentence leaves. */
    private fun blanks(entry: ResourceEntry): Int = StringResources.formatArguments(entry.texts.getValue("")).size
}
