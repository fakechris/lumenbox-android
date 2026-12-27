package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.generated.models.InboxSecret
import com.lumenopen.lumenbox.conversation.DeliverablePreviewTicket
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** What an inbox row says, and how a deliverable is opened (`INV-2762`). */
class InboxRowRulesTest {
    private fun item(kind: String, detail: String, secret: InboxSecret? = null) =
        InboxDecisionItem.from(InboxItem(id = "x", kind = kind, title = "Title", detail = detail, decision = true, actions = listOf("answer"), stepUpRequired = false, secret = secret))

    @Test
    fun `a secret's purpose is said on the row, before anything is typed into it`() {
        assertEquals("For the deploy", rowDetail(item("secret", detail = "", secret = InboxSecret(name = "token", description = "For the deploy"))))
        // What the row already says stands.
        assertEquals("Said in the detail", rowDetail(item("secret", detail = "Said in the detail", secret = InboxSecret(name = "token", description = "For the deploy"))))
    }

    @Test
    fun `a proposal to end the work says it stops the task`() {
        assertEquals(R.string.inbox_stop_task, stopLabel("close-proposal"))
        assertEquals(R.string.inbox_stop, stopLabel("exception"))
        assertEquals(R.string.inbox_stop, stopLabel("routine-paused"))
    }
}

class DeliverableOpeningTest {
    private val ticket = DeliverablePreviewTicket(id = "d_1", title = "Week 3/report: final.md", mimeType = "text/markdown", url = "/api/v1/deliverables/d_1/content", expiresAt = "2026-12-07T11:00:00Z")

    @Test
    fun `a path on the installation is not a browser's to open`() {
        assertEquals(DeliverableOpening.THROUGH_THE_INSTALLATION, deliverableOpening("/api/v1/deliverables/d_1/content"))
        assertEquals(DeliverableOpening.IN_A_BROWSER_TAB, deliverableOpening("https://files.example/s/ticket"))
        assertEquals(DeliverableOpening.IN_A_BROWSER_TAB, deliverableOpening("http://files.example:8787/s/ticket"))
        // Anything else — no scheme, another scheme — is not handed to a browser either.
        assertEquals(DeliverableOpening.THROUGH_THE_INSTALLATION, deliverableOpening("javascript:alert(1)"))
        assertEquals(DeliverableOpening.THROUGH_THE_INSTALLATION, deliverableOpening(""))
    }

    @Test
    fun `the file a deliverable is kept as carries its id and a name a file system holds`() {
        assertEquals("d_1-Week 3_report_ final.md", deliverableFileName(ticket))
        assertEquals("d_1-file", deliverableFileName(ticket.copy(title = "///")))
        assertEquals("示例报告.md", deliverableDisplayName(ticket.copy(title = "示例报告.md")))
        assertEquals("报告".repeat(30) + "报.md", deliverableDisplayName(ticket.copy(title = "报告".repeat(80) + ".md")))
    }

    @Test
    fun `file viewers match the media type without server parameters`() {
        assertEquals("text/plain", deliverableViewerType("text/plain; charset=utf-8"))
        assertEquals("text/plain", deliverableViewerType(" Text/Plain ; charset=utf-8"))
        assertEquals("application/pdf", deliverableViewerType("application/pdf"))
        assertEquals("application/octet-stream", deliverableViewerType(""))
        assertEquals("application/octet-stream", deliverableViewerType(" ; charset=utf-8"))
    }
}
