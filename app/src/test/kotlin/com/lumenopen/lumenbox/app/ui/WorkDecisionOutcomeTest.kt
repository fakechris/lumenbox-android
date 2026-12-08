package com.lumenopen.lumenbox.app.ui

import kotlin.coroutines.cancellation.CancellationException
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.inbox.WorkDecisionRefusedException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * How a decision made in a task's detail is reported (`INV-2762`): the decision's own outcome is
 * one thing, and whether the phone could read again afterwards is another.
 */
class WorkDecisionOutcomeTest {
    @Test
    fun `a decision the installation took is sent`() = runBlocking {
        assertEquals(DecisionResult.Sent, runWorkDecision { true })
    }

    @Test
    fun `a decision that waits for the network is queued, not failed`() = runBlocking {
        assertEquals(DecisionResult.Queued, runWorkDecision { false })
    }

    @Test
    fun `a refusal keeps the server's sentence`() = runBlocking {
        val result = runWorkDecision { throw WorkDecisionRefusedException("Another person already decided this task.", 409) }

        assertEquals(DecisionResult.Refused("Another person already decided this task."), result)
    }

    @Test
    fun `anything else that goes wrong is one failure, carrying its cause for the log`() = runBlocking {
        val cause = IllegalStateException("boom")

        assertEquals(DecisionResult.Failed(cause), runWorkDecision { throw cause })
    }

    @Test
    fun `the coroutine's own cancellation is not a failure`() {
        assertThrows(CancellationException::class.java) {
            runBlocking<Unit> { runWorkDecision { throw CancellationException("the dialog was closed") } }
        }
    }

    @Test
    fun `a read that fails after a decision that went is not passed on`() = runBlocking {
        var read = false

        // Offline the read always fails; the decision is still where it was put.
        afterWorkDecision(DecisionResult.Sent) {
            read = true
            throw IllegalStateException("offline")
        }

        assertTrue(read)
    }

    @Test
    fun `a read is made after a queued decision too`() = runBlocking {
        var read = false

        afterWorkDecision(DecisionResult.Queued) { read = true }

        assertTrue(read)
    }

    @Test
    fun `nothing is read after a decision that did not go`() = runBlocking {
        var read = false

        afterWorkDecision(DecisionResult.Failed(IllegalStateException("boom"))) { read = true }

        assertFalse(read)
    }

    @Test
    fun `the read's own cancellation is passed on`() {
        assertThrows(CancellationException::class.java) {
            runBlocking<Unit> { afterWorkDecision(DecisionResult.Sent) { throw CancellationException("the dialog was closed") } }
        }
    }

    @Test
    fun `a part that cannot be read is a value, not the end of everything after it`() = runBlocking {
        val cause = IllegalStateException("offline")

        // Cancellation is the coroutine's own business, not a part that failed.
        assertThrows(CancellationException::class.java) {
            runBlocking<Unit> { readPart<String> { throw CancellationException("the dialog was closed") } }
        }
        assertEquals(cause, readPart<String> { throw cause }.exceptionOrNull())
        assertEquals("read", readPart { "read" }.getOrThrow())
    }
}

/** Whoever made a change without leaving a name or an id is named in this app's words (`INV-2762`). */
class HistoryWhoResTest {
    @Test
    fun `a person and an agent each have their word, whatever the server calls them`() {
        assertEquals(R.string.work_detail_history_by_person, historyWhoRes("person"))
        assertEquals(R.string.work_detail_history_by_agent, historyWhoRes("agent"))
    }

    @Test
    fun `anything else is the installation itself`() {
        // A reminder, a check, a restart — and a kind this phone was not built with says the same.
        assertEquals(R.string.work_detail_history_by_system, historyWhoRes("system"))
        assertEquals(R.string.work_detail_history_by_system, historyWhoRes("installation"))
        assertEquals(R.string.work_detail_history_by_system, historyWhoRes("scheduler-unknown-to-this-phone"))
    }
}
