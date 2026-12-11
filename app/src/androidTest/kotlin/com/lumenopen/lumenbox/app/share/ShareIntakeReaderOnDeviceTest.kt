package com.lumenopen.lumenbox.app.share

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.text.SpannableString
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.share.RawShare
import com.lumenopen.lumenbox.share.ShareIntake
import com.lumenopen.lumenbox.share.ShareLimits
import com.lumenopen.lumenbox.share.ShareRejectionProblem
import com.lumenopen.lumenbox.share.ShareStep
import com.lumenopen.lumenbox.share.SharedStream
import com.lumenopen.lumenbox.share.StreamRead
import java.io.File
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Reading what another app hands over (`INV-2276`), on a device: the intent's own addresses —
 * extra and ClipData, once each — and the one provider of this app a test can reach, its own
 * diagnostics provider, through a real `ContentResolver`. A share of it is refused before it is
 * read, by its authority and by where its address leads.
 */
@RunWith(AndroidJUnit4::class)
class ShareIntakeReaderOnDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    @Suppress("DEPRECATION")
    fun anIntentHandsOverEveryAddressItWasGivenOnce() {
        val first = Uri.parse("content://some.other.app/document/1")
        val second = Uri.parse("content://some.other.app/document/2")
        val third = Uri.parse("content://some.other.app/document/3")
        val several = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(first, second, first))
            clipData = ClipData.newRawUri("share", third)
        }

        val share = ShareIntakeReader.read(several) ?: error("a SEND_MULTIPLE intent is a share")
        assertEquals(listOf(first.toString(), second.toString(), third.toString()), share.streams.map { it.uri })
        assertNull("`*/*` says nothing: what a thing is, is asked of its own address", share.streams.first().mimeType)

        val one = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, first)
            putExtra(Intent.EXTRA_SUBJECT, "A page")
            putExtra(Intent.EXTRA_TEXT, "Look at this")
        }
        val single = ShareIntakeReader.read(one) ?: error("a SEND intent is a share")
        assertEquals(listOf(first.toString()), single.streams.map { it.uri })
        assertEquals("text/plain", single.streams.single().mimeType)
        assertEquals("A page", single.subject)
        assertEquals("Look at this", single.text)

        assertNull("what is not a share is not read", ShareIntakeReader.read(Intent(Intent.ACTION_VIEW)))
        val empty = ShareIntakeReader.read(Intent(Intent.ACTION_SEND).setType("image/png")) ?: error("a SEND intent is a share")
        assertTrue("a type alone brings nothing", empty.streams.isEmpty())
    }

    @Test
    fun aFileServedByThisAppIsRefusedBeforeItIsRead() = runBlocking<Unit> {
        val directory = File(context.cacheDir, "diagnostics").apply { mkdirs() }
        val file = File(directory, "share-reader-test.txt").apply { writeText("count: 1\n") }
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", file)
            val stream = SharedStream(uri = uri.toString(), mimeType = "text/plain")

            // Through the resolver, this app's own provider answers — readable, as anything this app serves is.
            val described = ShareIntakeReader.describe(context.contentResolver, stream)
            assertEquals("share-reader-test.txt", described.displayName)
            val leadsTo = described.realPath ?: error("where the address leads could not be read")
            assertTrue(
                "the address leads into this app's own storage",
                ShareIntake.isInsidePrivateDirectory(leadsTo, ShareIntakeReader.privateDirectories(context)),
            )
            val read = ShareIntakeReader.read(context.contentResolver, stream, ShareLimits()) as StreamRead.Read
            assertEquals("count: 1\n", String(read.bytes, StandardCharsets.UTF_8))

            // So it is refused — by who serves it — and nothing of it is read for the share.
            val plan = ShareIntake.plan(
                share = RawShare(subject = null, text = "", streams = listOf(stream)),
                ownAuthorities = ShareIntakeReader.ownAuthorities(context),
                privateDirectories = ShareIntakeReader.privateDirectories(context),
            )
            assertEquals(listOf(ShareRejectionProblem.OWN_PROVIDER), plan.steps.map { (it as ShareStep.Refuse).problem })
            assertTrue(plan.toRead.isEmpty())
        } finally {
            file.delete()
        }
    }

    @Test
    fun textThatComesStyledIsReadWithItsWordsAlone() {
        // Styled, as a browser or a mail app may hand text over: a `CharSequence` that is no `String`.
        val styled = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, SpannableString("A page"))
            .putExtra(Intent.EXTRA_TEXT, SpannableString("Look at this"))

        val share = ShareIntakeReader.read(styled) ?: error("a SEND intent is a share")
        assertEquals("A page", share.subject)
        assertEquals("Look at this", share.text)
    }
}
