package com.lumenopen.lumenbox.app

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.AgentImageAttachment
import com.lumenopen.lumenbox.app.ui.decodeAttachmentPreview
import com.lumenopen.lumenbox.conversation.AttachmentImage
import com.lumenopen.lumenbox.conversation.AttachmentSummary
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
        val load: suspend (String, AttachmentSummary) -> AttachmentImage = { conversationId, request ->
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
        val missing = image("missing").copy(name = "historical.png", unavailable = true, deliverableId = "dl_one")
        val denied = image("denied").copy(name = "denied.png", deliverableId = "dl_two")
        val load: suspend (String, AttachmentSummary) -> AttachmentImage = { _, request ->
            assertEquals(denied.attachmentId, request.attachmentId)
            AttachmentImage.Unavailable
        }
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    Column {
                        AgentImageAttachment("conv", missing, 1.5f, load, onAccessRemoved = null) { Text("Explicit fallback") }
                        AgentImageAttachment("conv", denied, 1.5f, load, onAccessRemoved = null) { Text("Forbidden fallback") }
                    }
                }
            }
        }
        val deniedLabel = compose.activity.getString(R.string.conversation_image_unavailable, denied.name)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(deniedLabel).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(compose.activity.getString(R.string.conversation_image_unavailable, missing.name)).assertExists()
        compose.onNodeWithText("Explicit fallback").assertExists()
        compose.onNodeWithText("Forbidden fallback").assertDoesNotExist()
        compose.onNodeWithContentDescription(denied.name).assertDoesNotExist()
    }

    @Test
    fun largeBitmapIsSampledBeforeAllocation() = runBlocking {
        val bitmap = decodeAttachmentPreview(png(Color.Green, width = 4096, height = 2048))!!
        assertEquals(1024, bitmap.width)
        assertEquals(512, bitmap.height)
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
