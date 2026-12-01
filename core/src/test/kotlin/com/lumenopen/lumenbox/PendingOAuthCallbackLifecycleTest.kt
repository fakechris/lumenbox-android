package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.session.handlePendingOAuthCallback
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PendingOAuthCallbackLifecycleTest {
    @Test
    fun callbackStaysPendingUntilExchangeFinishes() = runTest {
        val exchange = CompletableDeferred<String>()
        var consumed = false

        val result = async {
            handlePendingOAuthCallback(
                callbackUri = "lumenbox://oauth/callback?code=fixture&state=fixture",
                onConsumed = { consumed = true },
            ) { exchange.await() }
        }
        runCurrent()

        assertFalse(consumed)
        exchange.complete("authenticated")
        assertEquals("authenticated", result.await().getOrThrow())
        assertTrue(consumed)
    }

    @Test
    fun lifecycleCancellationLeavesCallbackPendingForRetry() = runTest {
        var consumed = false
        val started = CompletableDeferred<Unit>()

        val job = launch {
            handlePendingOAuthCallback(
                callbackUri = "lumenbox://oauth/callback?code=fixture&state=fixture",
                onConsumed = { consumed = true },
            ) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        runCurrent()

        assertTrue(started.isCompleted)
        job.cancelAndJoin()
        assertFalse(consumed)
    }
}
