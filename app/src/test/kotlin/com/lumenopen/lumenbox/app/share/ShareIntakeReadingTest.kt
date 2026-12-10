package com.lumenopen.lumenbox.app.share

import com.lumenopen.lumenbox.share.ShareLimits
import com.lumenopen.lumenbox.share.ShareRejectionProblem
import com.lumenopen.lumenbox.share.SharedStream
import com.lumenopen.lumenbox.share.StreamRead
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * What is said of a file that could not be read for a share (`INV-2276`): a file that would not
 * open is unreadable, one past the limit is too large — the two are not said the same way.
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
}
