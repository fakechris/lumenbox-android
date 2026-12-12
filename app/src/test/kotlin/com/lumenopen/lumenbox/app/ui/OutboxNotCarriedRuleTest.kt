package com.lumenopen.lumenbox.app.ui

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What is said of the outbox after WorkManager answered an asking (`INV-2964`): one rule, read off itself. */
class OutboxNotCarriedRuleTest {
    private fun stands(carried: Boolean, somethingToCarry: Boolean, asItStood: Boolean) =
        outboxNotCarriedAfter(carried, somethingToCarry, asItStood)

    @Test
    fun `taken, the notice does not stand, whatever stood and whatever is left`() {
        assertFalse(stands(carried = true, somethingToCarry = true, asItStood = true), "something is set to carry it: nothing is left to say")
        assertFalse(stands(carried = true, somethingToCarry = false, asItStood = true), "and what stood of an asking before goes too: this asking carried the whole outbox")
    }

    @Test
    fun `not taken, with something to carry, it stands`() {
        assertTrue(stands(carried = false, somethingToCarry = true, asItStood = false), "it is said, for the asking may be made again")
        assertTrue(stands(carried = false, somethingToCarry = true, asItStood = true), "and stands still where it stood already")
    }

    @Test
    fun `not taken, with nothing to carry, it is as it stood`() {
        assertTrue(stands(carried = false, somethingToCarry = false, asItStood = true), "what stands was said of another asking, and nothing here took that one")
        assertFalse(stands(carried = false, somethingToCarry = false, asItStood = false), "and an asking that was not made raises nothing")
    }
}
