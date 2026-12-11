package com.lumenopen.lumenbox.share

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What another app hands over is looked at before it is read (`INV-2276`): an address that would make
 * this app read its own files is refused — by scheme, by the provider named in it, and by where the
 * address really leads. Everything else is taken, up to what a message may carry.
 */
class ShareIntakeTest {
    private val ownAuthorities = setOf("com.example.app.files", "com.example.app.diagnostics")
    // What the platform hands over: this app's directories, in each of the ways the device spells them.
    private val privateDirectories = listOf(
        "/data/user/0/com.example.app",
        "/data/data/com.example.app",
        "/data/user_de/0/com.example.app",
    )

    private fun stream(uri: String, realPath: String? = null, size: Long? = 3) =
        SharedStream(uri = uri, mimeType = "application/pdf", displayName = "report.pdf", sizeBytes = size, realPath = realPath)

    private fun refusal(step: ShareStep) = (step as ShareStep.Refuse).problem

    @Test
    fun `a file address is refused, whoever's file it names`() {
        for (uri in listOf(
            "file:///sdcard/Download/report.pdf",
            "file:///data/user/0/com.example.app/files/secret.db",
            "FILE:///data/data/com.example.app/cache/x",
        )) {
            val plan = ShareIntake.plan(RawShare(streams = listOf(stream(uri))), ownAuthorities, privateDirectories)

            assertEquals(listOf(ShareStep.Refuse("report.pdf", ShareRejectionProblem.FILE_ADDRESS)), plan.steps, uri)
        }
    }

    @Test
    fun `the app's own provider is refused, by the address and by where the address leads`() {
        // By the provider named in the address, wherever the path says the file is.
        val byAddress = ShareIntake.plan(
            RawShare(streams = listOf(stream("content://com.example.app.files/deliverables/a.txt", realPath = "/elsewhere/a.txt"))),
            ownAuthorities,
            privateDirectories,
        )
        assertEquals(ShareRejectionProblem.OWN_PROVIDER, refusal(byAddress.steps.single()))
        // Spelt in capitals: the same provider.
        val capitalised = ShareIntake.plan(
            RawShare(streams = listOf(stream("content://COM.EXAMPLE.APP.Diagnostics/diagnostics/log.txt"))),
            ownAuthorities,
            privateDirectories,
        )
        assertEquals(ShareRejectionProblem.OWN_PROVIDER, refusal(capitalised.steps.single()))
        // By where it leads, under an address that is not this app's: the device's own, say, or a proxy.
        for (path in listOf(
            "/data/user/0/com.example.app/cache/diagnostics/log.txt",
            "/data/data/com.example.app/databases/installations.db",
            "/data/user_de/0/com.example.app/files/key.bin",
            "/data/user/0/com.example.app/cache/../databases/x.db",
            "/data/user/0/com.example.app/files/deliverables/../a.txt (deleted)",
        )) {
            val plan = ShareIntake.plan(
                RawShare(streams = listOf(stream("content://com.android.providers.downloads.documents/42", realPath = path))),
                ownAuthorities,
                privateDirectories,
            )
            assertEquals(ShareRejectionProblem.PRIVATE_FILE, refusal(plan.steps.single()), path)
        }
    }

    @Test
    fun `another app's content address is taken, wherever inside that app it leads`() {
        for (path in listOf(
            "/data/user/0/com.tencent.mm/MicroMsg/Download/report.pdf",
            "/data/user/0/com.android.providers.downloads/cache/42",
            "pipe:[12345]",
            "/storage/emulated/0/Download/report.pdf",
            "/data/user/0/com.example.app.other/files/x",
            "/data/user/0/com.example.app/../other.app/files/x",
        )) {
            val plan = ShareIntake.plan(
                RawShare(streams = listOf(stream("content://com.android.providers.downloads.documents/42", realPath = path))),
                ownAuthorities,
                privateDirectories,
            )
            assertEquals(1, plan.toRead.size, path)
        }
    }

    @Test
    fun `a path is recognised under the private directories however it is written`() {
        assertTrue(ShareIntake.isInsidePrivateDirectory("/data/user/0/com.example.app", privateDirectories), "the directory itself")
        assertTrue(ShareIntake.isInsidePrivateDirectory("/data/user/0/./com.example.app//files/a", privateDirectories))
        assertFalse(ShareIntake.isInsidePrivateDirectory("/data/user/0/com.example.app", listOf("/data/user/0/com.example.app/files")), "above the directory")
        assertFalse(ShareIntake.isInsidePrivateDirectory("../com.example.app/files/a", privateDirectories), "relative")
        assertFalse(ShareIntake.isInsidePrivateDirectory("pipe:[1]", privateDirectories), "not a file")
    }

    @Test
    fun `links go into the text, and what is neither a file nor a link is refused`() {
        val plan = ShareIntake.plan(
            RawShare(
                subject = "A title",
                text = "https://example.com/a",
                streams = listOf(
                    stream("https://example.com/a", size = null),
                    stream("https://example.com/b", size = null),
                    stream("android.resource://com.example.app/raw/x"),
                    stream("mailto:someone@example.com"),
                    stream("   "),
                ),
            ),
            ownAuthorities,
            privateDirectories,
        )

        assertEquals("A title\nhttps://example.com/a\nhttps://example.com/b", plan.text)
        assertEquals(
            List(3) { ShareStep.Refuse("report.pdf", ShareRejectionProblem.UNSUPPORTED_ADDRESS) },
            plan.steps,
            "a link is not a step: there is nothing to read",
        )
    }

    @Test
    fun `a title goes before the text unless the text already has it`() {
        assertEquals("Report\nQ3 is up 4%.", ShareIntake.composeText("Report", "Q3 is up 4%.", emptyList()))
        assertEquals("Report\nQ3 is up 4%.", ShareIntake.composeText("  Report  ", "  Q3 is up 4%.  ", emptyList()))
        assertEquals("Report: Q3 is up 4%.", ShareIntake.composeText("Report", "Report: Q3 is up 4%.", emptyList()), "the text opens with the title")
        assertEquals("Q3 is up 4%.", ShareIntake.composeText(null, "Q3 is up 4%.", emptyList()))
        assertEquals("Report", ShareIntake.composeText("Report", "   ", emptyList()))
        assertEquals("", ShareIntake.composeText(" ", null, emptyList()))
    }

    @Test
    fun `more than a message carries, or more than the phone will read, is left out and said`() {
        val many = (1..12).map { stream("content://other.app/docs/$it", size = 10) }
        val plan = ShareIntake.plan(RawShare(streams = many), ownAuthorities, privateDirectories)

        assertEquals(10, plan.toRead.size)
        assertEquals(10, plan.steps.indexOfFirst { it is ShareStep.Refuse }, "the eleventh is the first left out")
        assertEquals(ShareRejectionProblem.TOO_MANY, refusal(plan.steps.last()))

        val limits = ShareLimits(maxAttachments = 10, maxFileBytes = 100, maxTotalBytes = 150)
        val sized = ShareIntake.plan(
            RawShare(
                streams = listOf(
                    stream("content://other.app/docs/1", size = 60),
                    stream("content://other.app/docs/2", size = 101),
                    stream("content://other.app/docs/3", size = 60),
                    stream("content://other.app/docs/4", size = 31),
                    stream("content://other.app/docs/5", size = null),
                ),
            ),
            ownAuthorities,
            privateDirectories,
            limits,
        )
        assertEquals(
            listOf(
                ShareStep.Keep(stream("content://other.app/docs/1", size = 60)),
                ShareStep.Refuse("report.pdf", ShareRejectionProblem.TOO_LARGE),
                ShareStep.Keep(stream("content://other.app/docs/3", size = 60)),
                ShareStep.Refuse("report.pdf", ShareRejectionProblem.TOO_MUCH_ALTOGETHER),
                ShareStep.Keep(stream("content://other.app/docs/5", size = null)),
            ),
            sized.steps,
            "a size the address did not say counts as nothing until it is read",
        )
    }

    @Test
    fun `what was not read, or was empty, or was larger than it said, is left out and said, in order`() {
        val streams = (1..5).map { stream("content://other.app/docs/$it", size = null) }
        val plan = ShareIntake.plan(RawShare(streams = streams), ownAuthorities, privateDirectories)
        val limits = ShareLimits(maxAttachments = 10, maxFileBytes = 100, maxTotalBytes = 150)

        val draft = ShareIntake.assemble(
            plan,
            listOf(
                StreamRead.Read(streams[0], ByteArray(60)),
                StreamRead.Failed(streams[1], ShareRejectionProblem.UNREADABLE),
                StreamRead.Read(streams[2], ByteArray(0)),
                StreamRead.Read(streams[3], ByteArray(101)),
                StreamRead.Read(streams[4], ByteArray(91)),
            ),
            limits,
        )

        assertEquals(listOf("share_0"), draft.attachments.map { it.localId })
        assertEquals(
            listOf(
                ShareRejection("report.pdf", ShareRejectionProblem.UNREADABLE),
                ShareRejection("report.pdf", ShareRejectionProblem.EMPTY_FILE),
                ShareRejection("report.pdf", ShareRejectionProblem.TOO_LARGE),
                ShareRejection("report.pdf", ShareRejectionProblem.TOO_MUCH_ALTOGETHER),
            ),
            draft.rejections,
        )
        assertFalse(draft.isEmpty)

        // What was refused before reading is said in its place, among the others.
        val mixed = ShareIntake.plan(RawShare(streams = listOf(streams[0], stream("file:///x"), streams[1])), ownAuthorities, privateDirectories)
        val fromMixed = ShareIntake.assemble(
            mixed,
            listOf(StreamRead.Read(streams[0], ByteArray(1)), StreamRead.Failed(streams[1], ShareRejectionProblem.UNREADABLE)),
            limits,
        )
        assertEquals(
            listOf(
                ShareRejection("report.pdf", ShareRejectionProblem.FILE_ADDRESS),
                ShareRejection("report.pdf", ShareRejectionProblem.UNREADABLE),
            ),
            fromMixed.rejections,
        )
        assertEquals(listOf("share_0"), fromMixed.attachments.map { it.localId })
    }

    @Test
    fun `a file the phone stopped reading at its limit is said as too large, not as unreadable`() {
        // The platform reads no further than a file may be large, and says why it stopped.
        val tooBigToRead = stream("content://other.app/docs/video", size = null)
        val plan = ShareIntake.plan(RawShare(streams = listOf(tooBigToRead)), ownAuthorities, privateDirectories)

        val draft = ShareIntake.assemble(plan, listOf(StreamRead.Failed(tooBigToRead, ShareRejectionProblem.TOO_LARGE)))

        assertTrue(draft.attachments.isEmpty())
        assertEquals(listOf(ShareRejection("report.pdf", ShareRejectionProblem.TOO_LARGE)), draft.rejections)
        assertTrue(draft.isEmpty)
    }

    @Test
    fun `names are cleaned to what an upload may carry`() {
        fun nameOf(displayName: String?, uri: String = "content://other.app/docs/report%20v2.pdf") =
            ShareIntake.fileName(SharedStream(uri = uri, displayName = displayName))

        assertEquals("report v2.pdf", nameOf("  report v2.pdf  "))
        assertEquals("a_b_c.txt", nameOf("a/b\\c.txt"), "no separator is kept in a name")
        assertEquals("report%20v2.pdf", nameOf(null), "the address's last stretch, as it is")
        assertEquals("x", nameOf("", uri = "content://other.app/docs/x?offset=1#page=2"))
        assertEquals("attachment", nameOf(null, uri = "content://other.app/"))
        assertEquals("attachment", nameOf(" / ", uri = "content://other.app/"), "a name that is all separators is no name")
        assertEquals("report%20v2.pdf", nameOf(" / "), "so the address's last stretch is taken instead")
        assertEquals(120, nameOf("n".repeat(300)).length, "what the contract allows")
    }

    @Test
    fun `a mime type the other app left open is that of a file of no particular kind`() {
        val stream = SharedStream(uri = "content://other.app/docs/1", mimeType = "*/*")
        val plan = ShareIntake.plan(RawShare(streams = listOf(stream)), ownAuthorities, privateDirectories)

        val draft = ShareIntake.assemble(plan, listOf(StreamRead.Read(stream, ByteArray(3))))

        assertEquals("application/octet-stream", draft.attachments.single().mimeType)
        assertEquals("file", draft.attachments.single().kind.wireName)
        assertTrue(ShareDraft("", emptyList(), emptyList()).isEmpty)
        assertTrue(ShareDraft("  ", emptyList(), emptyList()).isEmpty)
        assertFalse(ShareDraft("", draft.attachments, emptyList()).isEmpty)
    }

    @Test
    fun `a link is not left out because a longer one is said, nor said twice because the text has it`() {
        // Two addresses of which one is the start of the other: each is a link of its own.
        assertEquals(
            "https://example.com/report/12\nhttps://example.com/report/1",
            ShareIntake.composeText(null, null, listOf("https://example.com/report/12", "https://example.com/report/1")),
            "the second is not dropped for starting like the first",
        )

        // The text says the address as one of its own, however the sentence holds it.
        for (body in listOf(
            "See https://example.com/a",
            "See https://example.com/a.",
            "(https://example.com/a)",
            "看https://example.com/a这个",
            "https://example.com/a, then tell me",
        )) {
            assertEquals(body, ShareIntake.composeText(null, body, listOf("https://example.com/a")), "already said in: $body")
        }

        // The text says a longer address, of which this is only the start: this one is still said.
        assertEquals(
            "https://example.com/a.html\nhttps://example.com/a",
            ShareIntake.composeText(null, "https://example.com/a.html", listOf("https://example.com/a")),
        )
        // A letter written right before it makes it the tail of another address, which does not say it.
        assertEquals(
            "xhttps://example.com/a\nhttps://example.com/a",
            ShareIntake.composeText(null, "xhttps://example.com/a", listOf("https://example.com/a")),
        )
    }

    @Test
    fun `a link is its own address to its last character, beside another link`() {
        // Handed over as links, both: what would end an address in prose — a semicolon — is part
        // of the first one here, and does not make the second one said already.
        assertEquals(
            "https://example.com/a;\nhttps://example.com/a",
            ShareIntake.composeText(null, null, listOf("https://example.com/a;", "https://example.com/a")),
        )
        assertEquals("https://example.com/a;", ShareIntake.composeText(null, null, listOf("https://example.com/a;", "https://example.com/a;")))
        // In prose the rule of prose stands: a link the text says as an address is not said again.
        assertEquals("See https://example.com/a.", ShareIntake.composeText(null, "See https://example.com/a.", listOf("https://example.com/a")))
    }

    @Test
    fun `an image is held to what an upload takes of an image, a file of the same size is not`() {
        // The contract's upload: an image at most 10 MB, a voice note or another file at most 20 MB.
        val image = SharedStream(
            uri = "content://com.android.providers.media.documents/image%3A7",
            mimeType = "image/png",
            displayName = "shot.png",
            sizeBytes = 12_000_000L,
        )
        val pdf = stream("content://com.android.providers.downloads.documents/42", size = 12_000_000L)

        val plan = ShareIntake.plan(RawShare(streams = listOf(image, pdf)), ownAuthorities, privateDirectories)

        assertEquals(ShareRejectionProblem.TOO_LARGE_IMAGE, refusal(plan.steps[0]), "an image past 10 MB is left out, and said")
        assertTrue(plan.steps[1] is ShareStep.Keep, "a file of the same size goes on")

        // Told by the reading, where the address said nothing of the size.
        val unsized = image.copy(sizeBytes = null)
        val told = ShareIntake.assemble(
            ShareIntake.plan(RawShare(streams = listOf(unsized)), ownAuthorities, privateDirectories),
            listOf(StreamRead.Read(unsized, ByteArray(12_000_000))),
        )
        assertEquals(listOf(ShareRejection("shot.png", ShareRejectionProblem.TOO_LARGE_IMAGE)), told.rejections)
        assertTrue(told.attachments.isEmpty())

        // And one within it is taken.
        val within = image.copy(sizeBytes = 10_000_000L)
        assertTrue(ShareIntake.plan(RawShare(streams = listOf(within)), ownAuthorities, privateDirectories).steps.single() is ShareStep.Keep)
    }

    @Test
    fun `of what was handed over, only what may still go on is asked of what sent it`() = runTest {
        // Eleven files, this app's own provider, a path, and a link: ten files may go on.
        val files = (1..11).map { SharedStream(uri = "content://elsewhere.example/file-$it") }
        val handed = files.take(10) + listOf(
            stream("content://com.example.app.files/deliverables/a.txt"),
            stream("file:///sdcard/Download/report.pdf"),
            files[10],
            SharedStream(uri = "https://example.com/a"),
        )
        val asked = mutableListOf<String>()
        val plan = ShareIntake.planInOrder(
            share = RawShare(subject = "A page", text = "Look", streams = handed),
            ownAuthorities = ownAuthorities,
            privateDirectories = privateDirectories,
            describe = { described ->
                asked += described.uri
                described.copy(displayName = "report.pdf", realPath = "/elsewhere/report.pdf")
            },
        )

        assertEquals(files.take(10).map { it.uri }, asked, "the ten that go on, and no more: not this app's own, not a path, not the one past what a message carries, not a link")
        assertEquals(files.take(10).map { it.uri }, plan.toRead.map { it.uri })
        assertEquals(
            listOf(ShareRejectionProblem.OWN_PROVIDER, ShareRejectionProblem.FILE_ADDRESS, ShareRejectionProblem.TOO_MANY),
            plan.steps.filterIsInstance<ShareStep.Refuse>().map { it.problem },
            "and the rest are said, in the order they came",
        )
        assertEquals(ShareStep.Refuse("file-11", ShareRejectionProblem.TOO_MANY), plan.steps.last(), "the one past what a message carries by the name its address gives, as it was not asked")
        assertEquals("A page\nLook\nhttps://example.com/a", plan.text)
    }

    @Test
    fun `the asking stops with the reading that is no longer wanted`() = runTest {
        val files = (1..4).map { SharedStream(uri = "content://elsewhere.example/file-$it") }
        val asked = mutableListOf<String>()
        val held = CompletableDeferred<Unit>()
        val lettingGo = CompletableDeferred<Unit>()
        val reading = launch {
            ShareIntake.planInOrder(RawShare(streams = files), ownAuthorities, privateDirectories) { described ->
                asked += described.uri
                if (asked.size == 2) {
                    held.complete(Unit)
                    // What sent it takes its time, and takes no notice of the asking being given up.
                    withContext(NonCancellable) { lettingGo.await() }
                }
                described
            }
        }
        held.await()
        reading.cancel()
        lettingGo.complete(Unit)
        reading.join()

        assertEquals(files.take(2).map { it.uri }, asked, "the third is not asked for: nobody waits on the plan any more")
    }
}
