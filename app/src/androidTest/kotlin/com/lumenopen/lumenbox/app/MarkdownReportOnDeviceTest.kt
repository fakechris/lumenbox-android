package com.lumenopen.lumenbox.app

import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.ui.MarkdownRichContent
import com.lumenopen.lumenbox.app.ui.MeTheme
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.ConversationComposerAttachmentDrafts
import com.lumenopen.lumenbox.app.ui.ImmersiveStreamingConversationScreen
import com.lumenopen.lumenbox.conversation.AttachmentSummary
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.ConversationLoad
import com.lumenopen.lumenbox.conversation.DeliverablePreviewTicket
import com.lumenopen.lumenbox.conversation.messageRoleFor
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkdownReportOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val folder = TemporaryFolder()

    private val sample = """
        ## 三、主要方案

        | 名称 | 说明 | 评价 |
        | --- | --- | --- |
        | **Aurora** | 支持中文和 English 混排 | 适合需要快速浏览资料的团队。 |
        | **示例 Cloudberry Exchange** | 长文本表格中的换行和阅读体验 | 可用，详见[官网](https://example.org/) |

        ---

        详见[公开资料](https://example.org/details/overview)与**要点**。

        [下载 示例报告](/home/box/work/chats/fork/demo/outbox/示例报告.md)

        *以上仅为测试资料。*
    """.trimIndent()

    private fun tapLink(text: String, label: String) {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo()
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val point = layouts.single().getBoundingBox(text.indexOf(label)).center
        node.performTouchInput { click(point) }
        compose.waitForIdle()
    }

    @Test
    fun conversationLinksAndScrollableReport() {
        val opened = mutableListOf<String>()
        val handler = object : UriHandler {
            override fun openUri(uri: String) { opened.add(uri) }
        }
        val ticket = DeliverablePreviewTicket(
            "report", "示例报告.md", "application/octet-stream",
            url = "/api/v1/deliverables/report/content?link=sample",
            expiresAt = "2030-01-01T12:00:00Z",
        )
        val transport = ApiTransport {
            check(it.path == ticket.url)
            TransportResponse(200, body = (sample + "\n\n" + "报告正文\n\n".repeat(20) + "报告结束").encodeToByteArray())
        }
        val coordinator = ConversationAndBoardCoordinator("demo", InstallationStore(InMemoryKeyStoreVault(), folder.newFolder()), { transport })
        val message = CommittedMessage(
            id = "reply", conversationId = "demo", role = messageRoleFor("agent"), text = sample,
            createdAt = "2026-01-01T12:00:00Z",
            attachments = listOf(AttachmentSummary("a", ticket.title, ticket.mimeType, sizeBytes = 776L, deliverableId = ticket.id)),
            deliverableIds = listOf(ticket.id),
        )
        showReport(listOf(message), handler, coordinator, ticket)
        fun left(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.x
        assertEquals(left("名称"), left("示例 Cloudberry Exchange"), 1f)
        assertEquals(left("说明"), left("支持中文和 English 混排"), 1f)
        tapLink("可用，详见官网", "官网")
        tapLink("详见公开资料与要点。", "公开资料")
        assertEquals(listOf("https://example.org/", "https://example.org/details/overview"), opened)
        compose.onAllNodesWithText(ticket.title, substring = true, useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("776", substring = true, useUnmergedTree = true).assertExists()
        tapLink("下载 示例报告", "示例报告")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("报告结束").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(ticket.mimeType, substring = true).assertDoesNotExist()
        compose.onNodeWithText(ticket.expiresAt, substring = true).assertDoesNotExist()
        compose.onNodeWithText("报告结束").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.board_close)).assertIsDisplayed().performClick()
        compose.onNodeWithText("报告结束").assertDoesNotExist()
    }

    private fun showReport(
        messages: List<CommittedMessage>,
        handler: UriHandler,
        coordinator: ConversationAndBoardCoordinator,
        ticket: DeliverablePreviewTicket? = null,
    ) {
        val drafts = ConversationComposerAttachmentDrafts("demo")
        compose.runOnUiThread {
            compose.activity.setContent {
                CompositionLocalProvider(LocalUriHandler provides handler) {
                    ImmersiveStreamingConversationScreen(
                        conversationId = "demo", composerAttachmentDrafts = drafts, summary = null,
                        messages = messages, pendingQuestions = emptyList(), liveTurn = null,
                        agents = emptyList(), templates = emptyList(), skills = emptyList(), skillStatus = null,
                        isHostReachable = true, feedback = null, load = ConversationLoad.Loaded,
                        onRetry = {}, onUndeliveredAction = { _, _ -> }, onBackToList = {}, onStopTurn = {},
                        onCardAction = { _, _ -> }, onSendPrompt = { _, _ -> }, onOpenDeliverableId = {},
                        onOpenQuestionInbox = {}, conversationCoordinator = coordinator,
                        resolveDeliverablePreview = { id, _ -> ticket?.takeIf { it.id == id } },
                    )
                }
            }
        }
    }

    @Test
    fun earlierDeliveryOpensFromProseWithSaveAvailable() = openReport(false)

    @Test
    fun historicalReferenceWithoutAttachmentOpensWithSaveAvailable() = openReport(true)

    private fun openReport(historical: Boolean) {
        val label = "下载《Noop 与 Noob 对比研究》"
        val ticket = DeliverablePreviewTicket(
            "report", "对比研究.md", "text/markdown", sizeBytes = 17 * 1024L,
            url = "/api/v1/deliverables/report/content?link=sample", expiresAt = "2030-01-01T12:00:00Z",
        )
        val heading = "# 对比研究\r\n\r\n**核查范围：**源码与文档。\r\n"
        val bytes = (heading + " ".repeat(17 * 1024 - heading.encodeToByteArray().size)).encodeToByteArray()
        val transport = ApiTransport {
            check(it.path == ticket.url)
            TransportResponse(200, body = bytes)
        }
        val coordinator = ConversationAndBoardCoordinator("demo", InstallationStore(InMemoryKeyStoreVault(), folder.newFolder()), { transport })
        val first = CommittedMessage(
            id = "file", conversationId = "demo", role = messageRoleFor("agent"), kind = "agent",
            text = "", createdAt = "2026-01-01T12:00:00Z",
            attachments = listOf(AttachmentSummary("a", ticket.title, ticket.mimeType, sizeBytes = ticket.sizeBytes,
                deliverableId = ticket.id, unavailable = true)),
        )
        val reply = first.copy(id = "reply", attachments = emptyList(), text = """
            **核查范围：**源码与文档。

            [$label](/home/box/work/chats/fork/demo/outbox/对比研究.md)

            结论不变：**Noob 是 Noop 的 fork。**本次仅静态核查。
        """.trimIndent())
        val handler = object : UriHandler {
            override fun openUri(uri: String) = error("A report must not open in a browser")
        }
        val path = "/home/box/work/research/noop-noob/对比研究.md"
        val messages = if (historical) listOf(reply.copy(
            text = reply.text.replace("/home/box/work/chats/fork/demo/outbox/对比研究.md", path),
            fileReferences = listOf(com.lumenopen.lumenbox.generated.models.MessageFileReference(
                Uri.encode(path, "/"), ticket.title, ticket.id,
            )),
        )) else listOf(first, reply)
        showReport(messages, handler, coordinator, ticket)
        compose.onNodeWithText("核查范围：源码与文档。").assertExists()
        compose.onNodeWithText("结论不变：Noob 是 Noop 的 fork。本次仅静态核查。").assertExists()
        tapLink(label, "下载")
        val save = compose.activity.getString(R.string.board_save_file)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(save).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("对比研究").assertIsDisplayed()
        compose.onNodeWithText(save).assertIsEnabled()
    }

    @Test
    fun delayedPickerResultSavesOriginalAfterActivityRecreation() {
        val name = "对比研究.md"
        val source = "# 对比研究\r\n\r\n**核查范围：**源码与文档。\r\n"
        val saved = folder.newFile(name)
        val launchedWith = java.util.concurrent.atomic.AtomicReference<String>()
        compose.activityRule.scenario.onActivity {
            it.markdownSave.start(name, source) { launchedWith.set(it) }
        }
        compose.waitUntil(10_000) { launchedWith.get() != null }
        assertEquals(name, launchedWith.get())
        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity {
            check(it.markdownSave.busy)
            it.markdownSave.onDocument(Uri.fromFile(saved))
        }
        compose.waitUntil(10_000) { saved.length() == source.encodeToByteArray().size.toLong() }
        org.junit.Assert.assertArrayEquals(source.encodeToByteArray(), saved.readBytes())
    }

    @Test
    fun personImageOpensWithFreshAuthorization() {
        val bitmap = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream().apply {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        bitmap.recycle()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val metadataReads = java.util.concurrent.atomic.AtomicInteger()
        val path = "/api/v1/attachments/a"
        val transport = ApiTransport {
            when (it.path) {
                path -> {
                    metadataReads.incrementAndGet()
                    TransportResponse(200, body = """
                        {"id":"a","conversationId":"demo","name":"screen.png","mimeType":"image/png",
                         "sizeBytes":${bytes.size},"sha256":"$digest","url":"$path/content?link=sample",
                         "urlExpiresAt":"2030-01-01T12:00:00Z"}
                    """.trimIndent().encodeToByteArray())
                }
                "$path/content?link=sample" -> TransportResponse(200, body = bytes)
                else -> TransportResponse(404)
            }
        }
        val coordinator = ConversationAndBoardCoordinator("demo", InstallationStore(InMemoryKeyStoreVault(), folder.newFolder()), { transport })
        val upload = CommittedMessage(
            id = "upload", conversationId = "demo", role = messageRoleFor("person"), kind = "person",
            text = "", createdAt = "2026-01-01T12:00:00Z",
            attachments = listOf(AttachmentSummary("a", "screen.png", "image/png", attachmentId = "a")),
        )
        showReport(listOf(upload), object : UriHandler {
            override fun openUri(uri: String) = error("Not a browser link")
        }, coordinator)
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("screen.png").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithContentDescription("screen.png").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("screen.png").fetchSemanticsNodes().size == 2 }
        check(metadataReads.get() >= 2)
        compose.onNodeWithText(compose.activity.getString(R.string.board_close)).performClick()
    }

    @Test
    fun plainBlockKeepsIndentationAndCopiesWithoutALanguageHeader() {
        val body = "one\n    two"
        var copied = ""
        compose.runOnUiThread {
            compose.activity.setContent {
                MarkdownRichContent("```text\n$body\n```", onCopyCode = { copied = it })
            }
        }
        compose.onNodeWithText("text").assertDoesNotExist()
        val content = compose.onNodeWithText(body, substring = true).fetchSemanticsNode().boundsInRoot
        val copy = compose.onNodeWithText(compose.activity.getString(R.string.conversation_copy_plain))
        val bounds = copy.fetchSemanticsNode().boundsInRoot
        check(bounds.left >= content.right && bounds.top < content.bottom)
        copy.performClick()
        assertEquals(body, copied.trimEnd())
    }

    @Test
    fun displayAndInlineMathWithInvalidFallback() {
        val display = """
            \[
            p=\arg\min_{k\in\{0,\ldots,9\}}
            \left(\sum_{j=1}^{54}W_{k,j}\phi_j(X)\right)
            \]
        """.trimIndent()
        val sample = """
            用公式表示：
            $display
            其中：
            - \(X\)：输入图片；
            - \(\phi(X)\)：从图片计算出来的 54 个特征；
            - \(W\)：由字符串生成的 10×54 权重矩阵；
            - \(p\)：最终预测的数字。
        """.trimIndent()
        compose.runOnUiThread {
            compose.activity.setContent {
                MeTheme(null) {
                    Column {
                        Surface {
                            Column(Modifier.padding(16.dp)) { MarkdownRichContent(sample) }
                        }
                        MarkdownRichContent("\\(\\unknown{x}\\)")
                    }
                }
            }
        }
        compose.onNodeWithContentDescription(display).assertIsDisplayed()
        compose.onNodeWithText("\\(\\unknown{x}\\)").assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("54 个特征", substring = true, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        check(layouts.single().placeholderRects.single() != null)
    }
}
