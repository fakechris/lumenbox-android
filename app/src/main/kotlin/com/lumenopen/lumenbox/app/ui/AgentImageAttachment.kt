package com.lumenopen.lumenbox.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.conversation.AttachmentImage
import com.lumenopen.lumenbox.conversation.AttachmentSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private const val MAX_PREVIEW_EDGE = 1024
private val imageLoads = Semaphore(2)

private sealed interface ImagePreview {
    data class Ready(val bitmap: ImageBitmap) : ImagePreview
    data object Loading : ImagePreview
    data object Missing : ImagePreview
    data object Unavailable : ImagePreview
}

@Composable
internal fun AgentImageAttachment(
    conversationId: String,
    attachment: AttachmentSummary,
    aspectRatio: Float,
    loadImage: (suspend (String, AttachmentSummary) -> AttachmentImage)?,
    onAccessRemoved: (() -> Unit)?,
    fallback: (@Composable () -> Unit)? = null,
) {
    var preview by remember(conversationId, attachment, loadImage) {
        mutableStateOf<ImagePreview>(
            when {
                attachment.unavailable -> ImagePreview.Missing
                loadImage == null -> ImagePreview.Unavailable
                else -> ImagePreview.Loading
            },
        )
    }
    val accessRemoved by rememberUpdatedState(onAccessRemoved)
    LaunchedEffect(conversationId, attachment, loadImage) {
        if (attachment.unavailable || loadImage == null) return@LaunchedEffect
        preview = try {
            imageLoads.withPermit {
                when (val result = loadImage(conversationId, attachment)) {
                    is AttachmentImage.Available -> decodeAttachmentPreview(result.bytes)?.let(ImagePreview::Ready)
                        ?: ImagePreview.Unavailable
                    AttachmentImage.Missing -> ImagePreview.Missing
                    AttachmentImage.Unavailable -> ImagePreview.Unavailable
                }
            }
        } catch (err: CancellationException) {
            throw err
        } catch (err: Exception) {
            if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) accessRemoved?.invoke()
            ImagePreview.Unavailable
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).aspectRatio(aspectRatio),
    ) {
        val current = preview
        if (current is ImagePreview.Ready) {
            Image(current.bitmap, attachment.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        } else {
            Box(modifier = Modifier.padding(12.dp), contentAlignment = Alignment.BottomStart) {
                val sizeSuffix = attachment.sizeBytes?.let { " · ${LocalFormats.byteSize(LocalContext.current, it)}" }.orEmpty()
                Text(
                    if (current == ImagePreview.Loading) stringResource(R.string.conversation_image_attachment, attachment.name, sizeSuffix)
                    else stringResource(R.string.conversation_image_unavailable, attachment.name),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (preview == ImagePreview.Missing) fallback?.invoke()
}

internal suspend fun decodeAttachmentPreview(bytes: ByteArray): ImageBitmap? = withContext(Dispatchers.IO) {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    val edge = maxOf(options.outWidth, options.outHeight)
    if (options.outWidth <= 0 || options.outHeight <= 0) return@withContext null
    var sample = 1
    while ((edge - 1) / sample >= MAX_PREVIEW_EDGE) sample *= 2
    options.inJustDecodeBounds = false
    options.inSampleSize = sample
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}
