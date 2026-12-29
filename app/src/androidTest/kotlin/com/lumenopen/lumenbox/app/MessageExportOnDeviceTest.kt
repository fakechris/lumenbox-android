package com.lumenopen.lumenbox.app

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextRange
import com.lumenopen.lumenbox.app.ui.maskRange
import com.lumenopen.lumenbox.app.ui.MessageExportDialog
import com.lumenopen.lumenbox.app.ui.messageImage
import com.lumenopen.lumenbox.app.ui.prepareMessageShare
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.ExportMessage
import com.lumenopen.lumenbox.conversation.MessageRole
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MessageExportOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    fun revocationDiscardsTheImageAndRequiresAnotherReview() {
        val calls = AtomicInteger()
        val transport = ApiTransport {
            if (calls.incrementAndGet() == 2) TransportResponse(403)
            else TransportResponse(200, body = """{"items":[{"kind":"person","id":"m_a","text":"review •••"}]}""".toByteArray())
        }
        val directory = Files.createTempDirectory("export").toFile()
        val coordinator = ConversationAndBoardCoordinator("test", InstallationStore(InMemoryKeyStoreVault(), directory), { transport })
        val row = CommittedMessage("m_a", "c", role = OpenEnum.Known(MessageRole.USER, "user"),
            kind = "person", text = "local only", createdAt = "")
        val activity = compose.activity
        fun button(id: Int) = compose.onNodeWithText(activity.getString(id))
        compose.runOnUiThread {
            activity.setContent {
                MessageExportDialog("c", listOf(row, row.copy(id = "m_b", pendingSend = true, text = "pending")) +
                    List(60) { row.copy(id = "m_more$it", text = "long message ".repeat(30)) },
                    coordinator::previewMessageExport) {}
            }
        }
        val action = button(R.string.message_export_review).assertIsDisplayed().assertIsNotEnabled()
        button(R.string.conversation_question_cancel).assertIsDisplayed()
        assertTrue(action.fetchSemanticsNode().boundsInRoot.bottom <=
            compose.onNodeWithText(row.text).fetchSemanticsNode().boundsInRoot.top)
        compose.onNodeWithText("pending").assertDoesNotExist()
        compose.onNodeWithText(row.text).performClick()
        button(R.string.message_export_review).performClick()
        compose.onNodeWithText(row.text).assertDoesNotExist()
        button(R.string.message_export_partial).performClick()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetSelection))
            .performTextInputSelection(TextRange(0, 3))
        button(R.string.message_export_apply).performClick()
        compose.onNodeWithText("•••iew •••").performClick()
        button(R.string.message_export_hidden).assertIsDisplayed()
        button(R.string.message_export_preview).performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithText(activity.getString(R.string.message_export_share)).fetchSemanticsNodes().isNotEmpty()
        }
        button(R.string.message_export_share).performClick()
        button(R.string.message_export_access).assertIsDisplayed()
        button(R.string.message_export_share).assertDoesNotExist()
        button(R.string.message_export_review).performClick()
        button(R.string.message_export_hidden).assertIsDisplayed()
        button(R.string.conversation_back).performClick()
        button(R.string.conversation_question_cancel).performClick()
        assertEquals(3, calls.get())
        directory.deleteRecursively()
    }

    @Suppress("DEPRECATION")
    @Test
    fun theReadOnlyPngMatchesTheReviewedLongImagePixelForPixel() {
        val context = compose.activity
        val intro = "你好 Android •••\n".repeat(30)
        val report = intro + "姓名：Alex，明天交付。\n" + intro
        val start = report.indexOf("Alex")
        val edited = maskRange(report, TextRange(start + 4, start))
        assertEquals(intro + "姓名：•••，明天交付。\n" + intro, edited)
        val items = listOf(ExportMessage("m_a", "person", "remove me"),
            ExportMessage("m_b", "agent", edited))
        val image = context.messageImage(items, setOf("m_a"))
        assertTrue(image.height > 2048)
        assertFalse(image.sameAs(context.messageImage(items, emptySet())))
        assertTrue(image.sameAs(context.messageImage(listOf(items.first().copy(text = "different"), items.last()), setOf("m_a"))))
        val (file, chooser) = context.prepareMessageShare(image)
        try {
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("image/png", send.type)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.flags)
            assertFalse(send.hasExtra(Intent.EXTRA_TEXT))
            val uri = requireNotNull(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            assertEquals("content", uri.scheme)
            assertTrue(image.sameAs(context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it) }))
        } finally {
            file.delete()
        }
    }
}
