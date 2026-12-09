package com.lumenopen.lumenbox.app.share

import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import com.lumenopen.lumenbox.share.ShareTarget
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What the share sheet keeps between taps (`INV-2276`): the one text that goes, the place that
 * was picked, and who may be picked — decided here, apart from anything Android.
 */
class ShareIntakeStateTest {
    private val ada = ShareChoice.Agent("ada", "Ada")
    private val release = ShareChoice.Conversation("conv_release", "Release")

    @Test
    fun `the text is what was shared, then what was added under it`() {
        assertEquals("Look at this\n\nSummarise this", shareMessageText(shared = "Look at this", note = "Summarise this"))
        assertEquals("Look at this", shareMessageText(shared = "  Look at this ", note = " "), "a note that is only spaces adds nothing")
        assertEquals("Summarise this", shareMessageText(shared = "", note = "Summarise this"), "a link that went nowhere as text leaves the note alone")
        assertEquals("", shareMessageText(shared = " ", note = ""))
    }

    @Test
    fun `nothing is sent until a place is picked`() {
        val form = ShareIntakeForm()
        assertNull(form.chosen)
        assertNull(form.target)
        assertFalse(form.canSend(nothingToShare = false))

        val picked = form.choose(ada)
        assertEquals(ada, picked.chosen)
        assertEquals(ShareTarget.Agent("ada", "Ada"), picked.target)
        assertEquals(ShareKind.AGENT, picked.kind)
        assertTrue(picked.canSend(nothingToShare = false))
    }

    @Test
    fun `a share with nothing in it is not sent, wherever it is pointed`() {
        assertFalse(ShareIntakeForm(chosen = ada).canSend(nothingToShare = true))
    }

    @Test
    fun `picking a conversation turns to conversations with it`() {
        assertEquals(ShareKind.CONVERSATION, ShareIntakeForm().choose(release).kind)
        assertEquals(ShareTarget.Conversation("conv_release"), ShareIntakeForm().choose(release).target)
    }

    @Test
    fun `another kind of place lets go of what was picked under the first`() {
        val turned = ShareIntakeForm().choose(ada).ofKind(ShareKind.CONVERSATION)
        assertEquals(ShareKind.CONVERSATION, turned.kind)
        assertNull(turned.chosen, "the list would show nothing picked, so nothing is")

        val back = turned.choose(release).ofKind(ShareKind.AGENT)
        assertNull(back.chosen)
        assertEquals(ShareKind.AGENT, back.kind)
    }

    @Test
    fun `staying on the kind keeps what was picked`() {
        val picked = ShareIntakeForm().choose(ada)
        assertEquals(picked.chosen, picked.ofKind(ShareKind.AGENT).chosen)
    }

    @Test
    fun `a quick action's words take the note's place, and typing takes them back`() {
        val typed = ShareIntakeForm(note = "what I typed")
        assertEquals("Summarise this", typed.quickNote("Summarise this").note)
        assertEquals("what I typed instead", typed.quickNote("Summarise this").copy(note = "what I typed instead").note)
        assertEquals("Look at this\n\nSummarise this", typed.quickNote("Summarise this").message("Look at this"))
    }

    @Test
    fun `every agent may be picked, and only the conversations this phone may write in, the latest first`() {
        val grace = AgentDesktopSummary(id = "grace", name = "Grace")
        val readOnly = ConversationSummary(id = "conv_locked", title = "Locked", agentId = "ada", updatedAt = "2026-12-09T10:00:00Z", canWrite = false)
        val older = ConversationSummary(id = "conv_older", title = "Older", agentId = "ada", updatedAt = "2026-12-08T10:00:00Z")
        val untitled = ConversationSummary(id = "conv_latest", title = "", agentId = "ada", agentName = "Nova", updatedAt = "2026-12-09T11:00:00Z")

        val targets = ShareTargets.of(agents = listOf(grace, AgentDesktopSummary(id = "ada", name = "Ada")), conversations = listOf(readOnly, older, untitled))

        assertEquals(listOf("grace", "ada"), targets.agents.map { it.id }, "as the roster lists them")
        assertEquals(listOf("conv_latest", "conv_older"), targets.conversations.map { it.id })
        assertEquals("Nova", targets.conversations.first().name, "a conversation without a title is named by its agent")
        assertEquals(listOf("grace", "ada"), targets.of(ShareKind.AGENT).map { it.id })
        assertEquals(listOf("conv_latest", "conv_older"), targets.of(ShareKind.CONVERSATION).map { it.id })
        assertFalse(targets.isEmpty)
    }

    @Test
    fun `a phone with no agent and no conversation on it has nowhere to send`() {
        val empty = ShareTargets.of(agents = emptyList(), conversations = listOf(ConversationSummary(id = "conv_locked", title = "Locked", agentId = "ada", canWrite = false)))
        assertTrue(empty.isEmpty)
        assertTrue(empty.of(ShareKind.CONVERSATION).isEmpty())
    }
}
