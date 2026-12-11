package com.lumenopen.lumenbox.app.share

import com.lumenopen.lumenbox.share.ShareIntake
import com.lumenopen.lumenbox.share.ShareIntakePlan
import com.lumenopen.lumenbox.share.ShareLimits
import com.lumenopen.lumenbox.share.ShareRejectionProblem
import com.lumenopen.lumenbox.share.ShareStep
import com.lumenopen.lumenbox.share.SharedStream
import com.lumenopen.lumenbox.share.StreamRead
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What is said of a file that could not be read for a share (`INV-2276`): a file that would not
 * open is unreadable, one past the limit is too large — the two are not said the same way. And
 * a file is read only within what the share has room for left: ten of the largest size are not
 * all held in memory to have seven of them refused.
 */
class ShareIntakeReadingTest {
    private val stream = SharedStream(uri = "content://elsewhere.example/notes.txt", mimeType = "text/plain")
    private val limits = ShareLimits(maxFileBytes = 4)

    private fun problemOf(bytes: String?): ShareRejectionProblem =
        (ShareIntakeReader.readOpened(stream, limits, bytes?.toByteArray()?.inputStream()) as StreamRead.Failed).problem

    @Test
    fun `a file that would not open is unreadable`() {
        assertEquals(ShareRejectionProblem.UNREADABLE, problemOf(bytes = null))
    }

    @Test
    fun `a file past the limit is too large, and one within it is read whole`() {
        assertEquals(ShareRejectionProblem.TOO_LARGE, problemOf(bytes = "five!"))
        val read = ShareIntakeReader.readOpened(stream, limits, "four".toByteArray().inputStream()) as StreamRead.Read
        assertEquals("four", read.bytes.toString(Charsets.UTF_8))
    }

    /** A file of known bytes that counts what was read of it. */
    private class Counting(bytes: ByteArray) : java.io.ByteArrayInputStream(bytes) {
        var read = 0

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            super.read(buffer, offset, length).also { if (it > 0) read += it }
    }

    @Test
    fun `a file is read only within what is left of the whole share's room`() = runBlocking<Unit> {
        val limits = ShareLimits(maxFileBytes = 10, maxTotalBytes = 25)
        val sizes = listOf(10, 10, 10, 3)
        val files = sizes.indices.map { at -> SharedStream(uri = "content://elsewhere.example/file-$at.bin") }
        val opened = sizes.map { size -> Counting(ByteArray(size)) }
        val plan = ShareIntakePlan("", files.map { ShareStep.Keep(it) })

        val reads = ShareIntake.readWithin(plan, limits) { file, room, over ->
            ShareIntakeReader.readOpened(file, limits, opened[files.indexOf(file)], room, over)
        }
        val draft = ShareIntake.assemble(plan, reads, limits)

        assertEquals(listOf(10, 10, 6, 3), opened.map { it.read }, "the third is one byte past what is left, and no further")
        assertEquals(listOf(10, 10, 3), draft.attachments.map { it.bytes.size }, "the first two, and the one that still fits after")
        assertEquals(listOf(ShareRejectionProblem.TOO_MUCH_ALTOGETHER), draft.rejections.map { it.problem }, "said as the share's, not the file's")
    }

    @Test
    fun `a file past what one file may be is too large, wherever in the share it comes`() = runBlocking<Unit> {
        val limits = ShareLimits(maxFileBytes = 10, maxTotalBytes = 25)
        val twice = Counting(ByteArray(20))
        val file = SharedStream(uri = "content://elsewhere.example/big.bin")
        val plan = ShareIntakePlan("", listOf(ShareStep.Keep(file)))

        val read = ShareIntake.readWithin(plan, limits) { _, room, over -> ShareIntakeReader.readOpened(file, limits, twice, room, over) }

        assertEquals(11, twice.read, "one byte past what one file may be, and no further")
        assertEquals(ShareRejectionProblem.TOO_LARGE, (read.single() as StreamRead.Failed).problem)
    }

    @Test
    fun `a file is read within the room it is given, and one that will not open is unreadable`() = runBlocking<Unit> {
        val limits = ShareLimits(maxFileBytes = 10, maxTotalBytes = 25)
        val file = SharedStream(uri = "content://elsewhere.example/five.bin")

        val read = ShareIntakeReader.readOpenedBy(file, limits, room = 4, over = ShareRejectionProblem.TOO_MUCH_ALTOGETHER) { "five!".toByteArray().inputStream() }

        assertEquals(StreamRead.Failed(file, ShareRejectionProblem.TOO_MUCH_ALTOGETHER), read, "the room it was given, not the one file's")
        assertEquals(
            StreamRead.Failed(file, ShareRejectionProblem.UNREADABLE),
            ShareIntakeReader.readOpenedBy(file, limits, 4, ShareRejectionProblem.TOO_MUCH_ALTOGETHER) { throw java.io.FileNotFoundException("gone") },
        )
        assertEquals(StreamRead.Failed(file, ShareRejectionProblem.UNREADABLE), ShareIntakeReader.readOpenedBy(file, limits, 4, ShareRejectionProblem.TOO_MUCH_ALTOGETHER) { null }, "an opening that answered nothing")

        // An opening given up is not one of those: nobody waits on the reading any more.
        assertThrows(CancellationException::class.java) {
            runBlocking { ShareIntakeReader.readOpenedBy(file, limits, 4, ShareRejectionProblem.TOO_MUCH_ALTOGETHER) { throw CancellationException("no longer wanted") } }
        }
    }

    @Test
    fun `an image is read within what an upload takes of an image`() = runBlocking<Unit> {
        // The contract's upload: an image at most 10 MB, a voice note or another file at most 20 MB.
        val limits = ShareLimits(maxImageBytes = 8, maxFileBytes = 20, maxTotalBytes = 50)
        val image = SharedStream(uri = "content://elsewhere.example/shot.png", mimeType = "image/png")
        val twice = Counting(ByteArray(20))
        val plan = ShareIntakePlan("", listOf(ShareStep.Keep(image)))

        val read = ShareIntake.readWithin(plan, limits) { _, room, over -> ShareIntakeReader.readOpened(image, limits, twice, room, over) }

        assertEquals(9, twice.read, "one byte past what an upload takes of an image, and no further")
        assertEquals(ShareRejectionProblem.TOO_LARGE_IMAGE, (read.single() as StreamRead.Failed).problem)
    }

    /** A stream whose reading holds until the stream is closed — as one served slowly does. */
    private class Held : InputStream() {
        val closed = AtomicBoolean(false)
        val reading = CountDownLatch(1)

        private fun hold(): Int {
            reading.countDown()
            while (!closed.get()) Thread.sleep(2)
            throw IOException("closed")
        }

        override fun read(): Int = hold()

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = hold()

        override fun close() {
            closed.set(true)
        }
    }

    @Test
    fun `a reading that is no longer wanted is let off where it is held`() {
        val file = SharedStream(uri = "content://elsewhere.example/held.bin")
        val held = Held()
        // The reading in a coroutine of its own, on a thread of its own, as the sheet has it on the phone's.
        val reading = AtomicReference<Job?>(null)
        val ended = CountDownLatch(1)
        val outcome = AtomicReference<Result<StreamRead>?>(null)
        thread(isDaemon = true, name = "the-reading") {
            runBlocking {
                reading.set(coroutineContext.job)
                outcome.set(runCatching { ShareIntakeReader.readOpenedBy(file, limits, room = 4, over = ShareRejectionProblem.TOO_MUCH_ALTOGETHER) { held } })
                ended.countDown()
            }
        }
        assertTrue(held.reading.await(5, TimeUnit.SECONDS), "the reading is held")

        // Nobody waits on it any more: the sheet was dismissed.
        requireNotNull(reading.get()).cancel()

        assertTrue(ended.await(5, TimeUnit.SECONDS), "it did not end: the read is still held, though nobody wants it")
        assertTrue(held.closed.get(), "and the stream was closed, which is what let the read off")
        assertTrue(outcome.get()?.exceptionOrNull() is CancellationException, "it goes as it came: given up, not unreadable")
    }

    @Test
    fun `a reading that is no longer wanted reads no further`() {
        val file = SharedStream(uri = "content://elsewhere.example/goes-on.bin")
        // A stream that goes on giving as long as it is asked, and that being closed does not stop: only the
        // asking, between one read and the next, whether the reading is still wanted ends it.
        val reads = AtomicInteger(0)
        val reading = AtomicReference<Job?>(null)
        val given = object : InputStream() {
            override fun read(): Int = give()

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = give()

            private fun give(): Int {
                // Nobody waits on the reading any more, as of this read.
                if (reads.incrementAndGet() == 3) requireNotNull(reading.get()).cancel()
                return 1
            }
        }
        val ended = CountDownLatch(1)
        val outcome = AtomicReference<Result<StreamRead>?>(null)
        thread(isDaemon = true, name = "the-reading") {
            runBlocking {
                reading.set(coroutineContext.job)
                outcome.set(runCatching { ShareIntakeReader.readOpenedBy(file, limits, room = 1 shl 20, over = ShareRejectionProblem.TOO_MUCH_ALTOGETHER) { given } })
                ended.countDown()
            }
        }

        assertTrue(ended.await(5, TimeUnit.SECONDS), "it did not end")
        assertTrue(outcome.get()?.exceptionOrNull() is CancellationException, "given up, and not a file read")
        assertTrue(reads.get() < 20, "it went on reading after nobody wanted it: ${reads.get()} reads")
    }

    @Test
    fun `a reading given up at its last read is not brought back as a file read`() {
        val file = SharedStream(uri = "content://elsewhere.example/ends-here.bin")
        val reading = AtomicReference<Job?>(null)
        val given = object : InputStream() {
            override fun read(): Int = end()

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = end()

            private fun end(): Int {
                // Given up in the very read that finds the end of the file.
                requireNotNull(reading.get()).cancel()
                return -1
            }
        }
        val ended = CountDownLatch(1)
        val outcome = AtomicReference<Result<StreamRead>?>(null)
        thread(isDaemon = true, name = "the-reading") {
            runBlocking {
                // As the sheet has it: already on the threads made for waiting, so that nothing is dispatched
                // on the way back to the caller. That the scope it was read in goes as given up too is not
                // this test's to look at; what the reading itself came back as is.
                runCatching {
                    withContext(Dispatchers.IO) {
                        reading.set(coroutineContext.job)
                        outcome.set(runCatching { ShareIntakeReader.readOpenedBy(file, limits, room = 4, over = ShareRejectionProblem.TOO_MUCH_ALTOGETHER) { given } })
                    }
                }
            }
            ended.countDown()
        }

        assertTrue(ended.await(5, TimeUnit.SECONDS), "it did not end")
        assertTrue(outcome.get()?.exceptionOrNull() is CancellationException, "given up at the last: not brought back as a file that was read whole")
    }

    @Test
    fun `a file whose reading throws is unreadable, and the rest of the share is read on`() = runBlocking<Unit> {
        // The file opened — what sent it answered — and its bytes will not come: the pipe closed, or the file
        // went away between the asking and the reading. That is one file's to answer for, not the whole share's.
        val broken = SharedStream(uri = "content://elsewhere.example/broken.bin")
        val fine = SharedStream(uri = "content://elsewhere.example/fine.txt")
        val plan = ShareIntakePlan("", listOf(ShareStep.Keep(broken), ShareStep.Keep(fine)))
        val reads = ShareIntake.readWithin(plan, limits) { file, room, over ->
            ShareIntakeReader.readOpenedBy(file, limits, room, over) {
                if (file.uri == broken.uri) {
                    object : InputStream() {
                        override fun read(): Int = throw IOException("pipe closed")

                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = throw IOException("pipe closed")
                    }
                } else {
                    byteArrayOf(1, 2, 3).inputStream()
                }
            }
        }

        assertEquals(ShareRejectionProblem.UNREADABLE, (reads[0] as StreamRead.Failed).problem, "unreadable, and nothing more")
        assertTrue((reads[1] as StreamRead.Read).bytes.contentEquals(byteArrayOf(1, 2, 3)), "and the next file is read all the same")
        assertEquals(listOf(ShareRejectionProblem.UNREADABLE), ShareIntake.assemble(plan, reads, limits).rejections.map { it.problem })
    }

    @Test
    fun `a reading that is no longer wanted opens nothing more`() = runBlocking<Unit> {
        val files = (1..3).map { SharedStream(uri = "content://elsewhere.example/file-$it") }
        val opened = mutableListOf<String>()
        val held = CompletableDeferred<Unit>()
        val lettingGo = CompletableDeferred<Unit>()
        val reading = launch {
            ShareIntake.readWithin(ShareIntakePlan("", files.map { ShareStep.Keep(it) }), ShareLimits()) { file, _, _ ->
                opened += file.uri
                if (opened.size == 1) {
                    held.complete(Unit)
                    // What sent it takes its time, and takes no notice of the reading being given up.
                    withContext(NonCancellable) { lettingGo.await() }
                }
                StreamRead.Read(file, ByteArray(0))
            }
        }
        held.await()
        reading.cancel()
        lettingGo.complete(Unit)
        reading.join()

        assertEquals(listOf(files[0].uri), opened, "the sheet that wanted it is gone: the second file is not opened")
    }
}
