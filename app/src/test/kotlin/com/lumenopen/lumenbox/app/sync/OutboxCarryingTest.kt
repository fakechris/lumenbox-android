package com.lumenopen.lumenbox.app.sync

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.work.Operation
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Whether WorkManager took an asking, read from the asking (`INV-2955`) — over a stand-in for its
 * [Operation], ended as the test says and not before. WorkManager itself cannot be come by in a
 * unit test; its asking is what every caller reads, and this is how it is read.
 */
class OutboxCarryingTest {

    /** WorkManager's [Operation], over a result ended as the test says it ended. */
    private class Asking : Operation, ListenableFuture<Operation.State.SUCCESS> {
        private val ended = CountDownLatch(1)
        private val listening = CountDownLatch(1)
        private var cameOfIt: Any? = null
        private val toTell = mutableListOf<Pair<Runnable, Executor>>()
        private var cancelled = false

        override fun getResult(): ListenableFuture<Operation.State.SUCCESS> = this

        override fun getState(): LiveData<Operation.State> = MutableLiveData(Operation.SUCCESS)

        /** WorkManager took the request. */
        fun endsWell() = ends(Operation.SUCCESS)

        /** WorkManager did not take the request, for [err]: said in the result, thrown nowhere. */
        fun failsWith(err: Throwable) = ends(err)

        private fun ends(came: Any?) {
            cameOfIt = came
            ended.countDown()
            toTell.forEach { (tell, on) -> on.execute(tell) }
        }

        /** Whether the asking is waited on — as one is whose waiting was given up. */
        fun isWaitedFor(): Boolean = listening.await(5, TimeUnit.SECONDS)

        override fun addListener(listener: Runnable, executor: Executor) {
            if (isDone) executor.execute(listener) else toTell += listener to executor
            listening.countDown()
        }

        override fun isDone(): Boolean = ended.count == 0L

        override fun isCancelled(): Boolean = cancelled

        override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
            cancelled = true
            ends(CancellationException())
            return true
        }

        override fun get(): Operation.State.SUCCESS {
            ended.await()
            (cameOfIt as? Throwable)?.let { throw ExecutionException(it) }
            return cameOfIt as Operation.State.SUCCESS
        }

        override fun get(timeout: Long, unit: TimeUnit): Operation.State.SUCCESS = get()
    }

    /** [block] read off the asking, bounded: an asking that is never said of fails the test, and does not hang it. */
    private fun <T> reading(block: suspend CoroutineScope.() -> T): T = runBlocking { withTimeout(10_000) { block() } }

    @Test
    fun `an asking WorkManager took is said taken`() = reading {
        val asking = Asking()
        val taken = async { took(asking) }
        asking.endsWell()

        assertTrue(taken.await())
    }

    @Test
    fun `an asking that ended well before it was read is said taken`() = reading {
        assertTrue(took(Asking().also { it.endsWell() }))
    }

    @Test
    fun `an asking WorkManager failed was not taken`() = reading {
        val asking = Asking()
        val taken = async { took(asking) }
        asking.failsWith(IllegalStateException("the request was not written"))

        assertFalse(taken.await(), "WorkManager throws nothing for a request it would not take: it is said in the result, and here it is read")
    }

    @Test
    fun `an asking WorkManager cancelled was not taken`() = reading {
        val asking = Asking()
        val taken = async { took(asking) }
        asking.cancel(false)

        assertFalse(taken.await())
    }

    @Test
    fun `nothing is said of an asking before it has ended`() = reading {
        val asking = Asking()
        val said = AtomicInteger(-1)
        val job = launch(Dispatchers.Default) { said.set(if (took(asking)) 1 else 0) }
        assertTrue(asking.isWaitedFor(), "the asking is being waited on")

        delay(200)
        assertEquals(-1, said.get(), "and nothing is said of it while it is under way")

        asking.endsWell()
        job.join()
        assertEquals(1, said.get())
    }

    @Test
    fun `a waiting given up is given up, and the asking goes on`() = reading {
        val asking = Asking()
        val job = launch(Dispatchers.Default) { took(asking) }
        assertTrue(asking.isWaitedFor(), "the asking is being waited on")

        job.cancelAndJoin()
        assertFalse(asking.isCancelled, "what was asked of WorkManager is not taken back: it may yet be taken")

        // And its ending, after the waiting was given up, is nobody's to hear: it is not said anywhere.
        asking.endsWell()
    }

    @Test
    fun `an asking made is said as WorkManager said of it`() = reading {
        val taken = Asking()
        val carrying = async { carried({ taken }) { error("the asking was made") } }
        taken.failsWith(IllegalStateException("the request was not written"))

        assertFalse(carrying.await())
    }

    @Test
    fun `an asking that could not be made was not taken, and what came of it is told`() = reading {
        val told = mutableListOf<Exception>()
        val notMade = IllegalStateException("WorkManager is not initialized")

        assertFalse(carried({ throw notMade }) { told += it }, "nothing is thrown to the person for it: it is said that nothing is set to go")

        assertEquals(listOf(notMade), told, "and what came of the asking is told, to be kept where logs are")
    }

    @Test
    fun `a waiting given up while the asking is made is given up, and is not said a failure`() = reading {
        val givenUp = assertThrows<CancellationException> {
            carried({ throw CancellationException("given up") }) { error("a giving up is not an asking that could not be made") }
        }

        assertEquals("given up", givenUp.message)
    }
}
