package com.lumenopen.lumenbox.app

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionRuntimeOnDeviceTest {
    @Test
    fun activityAndBackgroundJobsReleaseOnlyTheirOwnUse() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val first = SessionRuntime.acquire(app)
        val original = first.runtime
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                first.close()
                first.close()
                val started = CompletableDeferred<SessionRuntime>()
                val job = launch(Dispatchers.IO) {
                    SessionRuntime.acquire(app).use { lease ->
                        started.complete(lease.runtime)
                        awaitCancellation()
                    }
                }
                val worker = started.await()
                job.cancelAndJoin()
                assertSame(original.personal("mac-a"), worker.personal("mac-a"))
                assertNotSame(original.personal("mac-a"), worker.personal("mac-b"))
                assertSame(original.organisation, worker.organisation)
                SessionRuntime.acquire(app).use { push ->
                    assertSame(original, push.runtime)
                }
            }
        } finally {
            first.close()
        }
        SessionRuntime.acquire(app).use { next ->
            assertNotSame(original, next.runtime)
            assertSame(original.store, next.runtime.store)
        }
    }
}
