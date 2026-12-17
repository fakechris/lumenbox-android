package com.lumenopen.lumenbox.app

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.AgentImageAttachment
import com.lumenopen.lumenbox.app.ui.AttachmentImageLoader
import com.lumenopen.lumenbox.app.ui.AttachmentPreviewCache
import com.lumenopen.lumenbox.app.ui.decodeAttachmentPreview
import com.lumenopen.lumenbox.conversation.AttachmentImage
import com.lumenopen.lumenbox.conversation.AttachmentSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class AgentImageAttachmentOnDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun sameNameChangedIdRendersTheOtherImagesPixels() {
        val first = image("one")
        val second = image("two")
        val attachment = mutableStateOf(first)
        val images = mapOf("one" to png(Color.Red), "two" to png(Color.Blue))
        val load: AttachmentImageLoader = { conversationId, request, _ ->
            assertEquals("conv", conversationId)
            AttachmentImage.Available(images.getValue(request.attachmentId!!))
        }
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    AgentImageAttachment("conv", attachment.value, 1.5f, load, onAccessRemoved = null)
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(first.name).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(Color.Red.toArgb(), imageCenterColor(first.name))

        compose.runOnIdle { attachment.value = second }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription(second.name)).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(Color.Blue.toArgb(), imageCenterColor(second.name))
    }

    @Test
    fun missingSnapshotShowsFallbackButDeniedImageDoesNot() {
        val missing = image("missing").copy(name = "historical.png", deliverableId = "dl_one")
        val denied = image("denied").copy(name = "denied.png", deliverableId = "dl_two")
        val load: AttachmentImageLoader = { _, request, _ ->
            if (request.attachmentId == missing.attachmentId) AttachmentImage.Missing else AttachmentImage.Denied
        }
        var opened: String? = null
        val open: (String) -> Unit = { opened = it }
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    Column {
                        AgentImageAttachment("conv", missing, 1.5f, load, onAccessRemoved = null, onOpenDeliverable = open)
                        AgentImageAttachment("conv", denied, 1.5f, load, onAccessRemoved = null, onOpenDeliverable = open)
                    }
                }
            }
        }
        val deniedLabel = compose.activity.getString(R.string.conversation_image_denied, denied.name)
        val missingLabel = compose.activity.getString(R.string.conversation_image_missing, missing.name)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(deniedLabel).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText(missingLabel).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(compose.activity.getString(R.string.conversation_deliverable_card_preview)).performClick()
        compose.runOnIdle { assertEquals("dl_one", opened) }
        compose.onNodeWithContentDescription(denied.name).assertDoesNotExist()
    }

    @Test
    fun deniedImageRetriesAfterAccessIsRestored() {
        val attachment = image("denied")
        val bytes = png(Color.Green)
        var calls = 0
        val load: AttachmentImageLoader = { conversationId, request, digest ->
            assertEquals("conv", conversationId)
            assertEquals(attachment.attachmentId, request.attachmentId)
            assertEquals(null, digest)
            if (++calls == 1) AttachmentImage.Denied else AttachmentImage.Available(bytes)
        }
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    AgentImageAttachment("conv", attachment, 1.5f, load, onAccessRemoved = null)
                }
            }
        }
        val denied = compose.activity.getString(R.string.conversation_image_denied, attachment.name)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(denied).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(attachment.name).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.conversation_image_retry)).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(attachment.name).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { assertEquals(2, calls) }
    }

    @Test
    fun networkFailureRetriesButExpiredSessionOpensSignIn() {
        val attachment = image("remote")
        var calls = 0
        var signIns = 0
        val load: AttachmentImageLoader = { _, _, _ ->
            if (++calls == 1) AttachmentImage.Retryable else AttachmentImage.SignInRequired
        }
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    AgentImageAttachment("conv", attachment, 1.5f, load, onAccessRemoved = null, onSignIn = { signIns++ })
                }
            }
        }
        val retry = compose.activity.getString(R.string.conversation_image_retry)
        val signIn = compose.activity.getString(R.string.me_action_sign_in_again)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(retry).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(compose.activity.getString(R.string.conversation_image_network_error, attachment.name)).assertExists()
        compose.onNodeWithText(retry).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(signIn).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(compose.activity.getString(R.string.conversation_image_sign_in, attachment.name)).assertExists()
        compose.onNodeWithText(retry).assertDoesNotExist()
        compose.onNodeWithText(signIn).performClick()
        compose.runOnIdle { assertEquals(1, signIns) }
    }

    @Test
    fun personalMacAuthRetryMakesAnotherAuthenticatedImageRequest() {
        val attachment = image("personal")
        var requests = 0
        var reconnects = 0
        val bytes = png(Color.Green)
        val load: AttachmentImageLoader = { _, _, _ ->
            if (++requests == 1) AttachmentImage.SignInRequired else AttachmentImage.Available(bytes)
        }
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    AgentImageAttachment(
                        "conv", attachment, 1.5f, load, onAccessRemoved = null,
                        onReconnect = { reconnects++ },
                    )
                }
            }
        }
        val retry = compose.activity.getString(R.string.conversation_image_retry)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(retry).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(compose.activity.getString(R.string.conversation_image_connection_required, attachment.name)).assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.shell_reconnect)).assertDoesNotExist()
        compose.onNodeWithText(retry).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(attachment.name).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle {
            assertEquals(2, requests)
            assertEquals(0, reconnects)
        }
    }

    @Test
    fun previewIsReusedOnlyAfterAuthorizationAndEvictedOnDenial() {
        val shown = mutableStateOf(true)
        val attachment = image("cached")
        val bytes = png(Color.Green)
        val cache = AttachmentPreviewCache()
        val recheck = CompletableDeferred<AttachmentImage>()
        var calls = 0
        val load: AttachmentImageLoader = { _, _, digest ->
            when (++calls) {
                1 -> AttachmentImage.Available(bytes, "verified")
                2 -> {
                    assertEquals("verified", digest)
                    recheck.await()
                }
                3 -> {
                    assertEquals("verified", digest)
                    AttachmentImage.Denied
                }
                else -> {
                    assertEquals(null, digest)
                    AttachmentImage.Denied
                }
            }
        }
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    if (shown.value) {
                        AgentImageAttachment("conv", attachment, 1.5f, load, onAccessRemoved = null, cache = cache)
                    }
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(attachment.name).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { shown.value = false }
        compose.onNodeWithContentDescription(attachment.name).assertDoesNotExist()
        compose.runOnIdle { shown.value = true }
        compose.onNodeWithContentDescription(attachment.name).assertDoesNotExist()
        recheck.complete(AttachmentImage.Revalidated)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(attachment.name).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(attachment.name).assertExists()

        repeat(2) {
            compose.runOnIdle { shown.value = false }
            compose.onNodeWithContentDescription(attachment.name).assertDoesNotExist()
            compose.runOnIdle { shown.value = true }
            val denied = compose.activity.getString(R.string.conversation_image_denied, attachment.name)
            compose.waitUntil(5_000) { compose.onAllNodesWithText(denied).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(attachment.name).assertDoesNotExist()
        }
        compose.runOnIdle { assertEquals(4, calls) }
    }

    @Test
    fun largeBitmapIsSampledBeforeAllocation() = runBlocking {
        val bytes = png(Color.Green, width = 4096, height = 2048)
        val widthLimited = decodeAttachmentPreview(bytes, target = IntSize(768, 512))!!
        assertEquals(512, widthLimited.width)
        assertEquals(256, widthLimited.height)
        val heightLimited = decodeAttachmentPreview(bytes, target = IntSize(1024, 200))!!
        assertEquals(256, heightLimited.width)
        assertEquals(128, heightLimited.height)
    }

    private fun image(id: String) = AttachmentSummary(id, "same.png", "image/png", attachmentId = id)

    private fun imageCenterColor(name: String): Int {
        val pixels = compose.onNodeWithContentDescription(name).captureToImage().toPixelMap()
        return pixels[pixels.width / 2, pixels.height / 2].toArgb()
    }

    private fun png(color: Color, width: Int = 8, height: Int = 8): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color.toArgb())
            ByteArrayOutputStream().apply { bitmap.compress(Bitmap.CompressFormat.PNG, 100, this) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
