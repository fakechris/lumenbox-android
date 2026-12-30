package com.lumenopen.lumenbox.app.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.conversation.AttachmentImage
import com.lumenopen.lumenbox.conversation.AttachmentSummary
import com.lumenopen.lumenbox.conversation.attachmentImageFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private const val MAX_PREVIEW_EDGE = 1024
private val imageLoads = Semaphore(2)

internal typealias AttachmentImageLoader = suspend (String, AttachmentSummary, String?) -> AttachmentImage

internal class AttachmentPreviewCache {
    data class Key(val conversationId: String, val attachmentId: String, val target: IntSize)
    data class Entry(val bitmap: ImageBitmap, val sha256: String)

    private val bitmaps = object : LruCache<Key, Entry>(16 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: Entry): Int = value.bitmap.width * value.bitmap.height * 4
    }

    operator fun get(key: Key): Entry? = bitmaps.get(key)
    operator fun set(key: Key, entry: Entry) {
        bitmaps.put(key, entry)
    }

    fun evictAttachment(key: Key) {
        bitmaps.snapshot().keys.filter {
            it.conversationId == key.conversationId && it.attachmentId == key.attachmentId
        }.forEach { bitmaps.remove(it) }
    }
}

private sealed interface ImagePreview {
    data class Ready(val bitmap: ImageBitmap) : ImagePreview
    data object Loading : ImagePreview
    data class Failed(val reason: AttachmentImage) : ImagePreview
}

@Composable
internal fun AgentImageAttachment(
    conversationId: String,
    attachment: AttachmentSummary,
    aspectRatio: Float,
    loadImage: AttachmentImageLoader?,
    onAccessRemoved: (() -> Unit)?,
    onSignIn: (() -> Unit)? = null,
    onReconnect: (() -> Unit)? = null,
    onOpenDeliverable: ((String) -> Unit)? = null,
    cache: AttachmentPreviewCache? = null,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val previewHeight = minOf(maxWidth / aspectRatio, 180.dp)
        val target = with(LocalDensity.current) {
            IntSize(
                maxWidth.roundToPx().coerceIn(1, MAX_PREVIEW_EDGE),
                previewHeight.roundToPx().coerceIn(1, MAX_PREVIEW_EDGE),
            )
        }
        var expanded by remember(conversationId, attachment.attachmentId, loadImage) { mutableStateOf(false) }
        if (expanded) {
            Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                Surface(Modifier.fillMaxSize()) {
                    Column(horizontalAlignment = Alignment.End) {
                        TextButton(onClick = { expanded = false }) { Text(stringResource(R.string.board_close)) }
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            AgentImagePreview(
                                conversationId, attachment, Dp.Unspecified, loadImage, onAccessRemoved, onSignIn,
                                onReconnect, onOpenDeliverable, null, IntSize(2048, 2048),
                            )
                        }
                    }
                }
            }
        }
        AgentImagePreview(
            conversationId, attachment, previewHeight, loadImage, onAccessRemoved, onSignIn,
            onReconnect, onOpenDeliverable, cache, target, onExpand = { expanded = true },
        )
    }
}

@Composable
private fun AgentImagePreview(
    conversationId: String,
    attachment: AttachmentSummary,
    previewHeight: Dp,
    loadImage: AttachmentImageLoader?,
    onAccessRemoved: (() -> Unit)?,
    onSignIn: (() -> Unit)?,
    onReconnect: (() -> Unit)?,
    onOpenDeliverable: ((String) -> Unit)?,
    cache: AttachmentPreviewCache?,
    target: IntSize,
    onExpand: (() -> Unit)? = null,
) {
    val cacheKey = attachment.attachmentId?.let { AttachmentPreviewCache.Key(conversationId, it, target) }
    var attempt by remember(conversationId, attachment.attachmentId, loadImage) { mutableStateOf(0) }
    var preview by remember(cacheKey, attachment.unavailable, attachment.kind, attachment.mimeType, loadImage, cache, attempt) {
        mutableStateOf<ImagePreview>(
            when {
                attachment.unavailable -> ImagePreview.Failed(AttachmentImage.Missing)
                loadImage == null -> ImagePreview.Failed(AttachmentImage.Retryable)
                else -> ImagePreview.Loading
            },
        )
    }
    val accessRemoved by rememberUpdatedState(onAccessRemoved)
    LaunchedEffect(cacheKey, attachment.unavailable, attachment.kind, attachment.mimeType, loadImage, cache, attempt) {
        if (attachment.unavailable && cacheKey != null) cache?.evictAttachment(cacheKey)
        if (loadImage == null || preview != ImagePreview.Loading) return@LaunchedEffect
        preview = try {
            imageLoads.withPermit {
                val cached = cacheKey?.let { cache?.get(it) }
                when (val result = loadImage(conversationId, attachment, cached?.sha256)) {
                    AttachmentImage.Revalidated -> cached?.bitmap?.let(ImagePreview::Ready)
                        ?: ImagePreview.Failed(AttachmentImage.Unavailable)
                    is AttachmentImage.Available -> {
                        val bitmap = decodeAttachmentPreview(result.bytes, target)
                        val digest = result.sha256
                        if (bitmap == null) ImagePreview.Failed(AttachmentImage.Unavailable) else {
                            if (cacheKey != null && digest != null) {
                                cache?.set(cacheKey, AttachmentPreviewCache.Entry(bitmap, digest))
                            }
                            ImagePreview.Ready(bitmap)
                        }
                    }
                    else -> ImagePreview.Failed(result)
                }
            }
        } catch (err: CancellationException) {
            throw err
        } catch (err: Exception) {
            if (err is ApiEnvelopeException) {
                if (err.envelope.isAccessRemoved) accessRemoved?.invoke()
                ImagePreview.Failed(attachmentImageFailure(err.statusCode, err.envelope.code))
            } else ImagePreview.Failed(AttachmentImage.Unavailable)
        }
        val failure = (preview as? ImagePreview.Failed)?.reason
        if (cacheKey != null && (failure == AttachmentImage.Missing || failure == AttachmentImage.Denied ||
                failure == AttachmentImage.SignInRequired)
        ) cache?.evictAttachment(cacheKey)
    }

    val current = preview
    if (current is ImagePreview.Ready) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(10.dp),
            modifier = if (onExpand == null) Modifier.fillMaxSize()
                else Modifier.fillMaxWidth().height(previewHeight).clickable(onClick = onExpand),
        ) {
            Image(current.bitmap, attachment.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    } else {
        val failure = (current as? ImagePreview.Failed)?.reason
        Column {
            Column(
                Modifier.fillMaxWidth()
                    .then(if (failure == null && onExpand != null) Modifier.height(previewHeight) else Modifier)
                    .padding(12.dp),
            ) {
                val sizeSuffix = attachment.sizeBytes?.let { " · ${LocalFormats.byteSize(LocalContext.current, it)}" }.orEmpty()
                Text(
                    when (failure) {
                        null -> stringResource(R.string.conversation_image_attachment, attachment.name, sizeSuffix)
                        AttachmentImage.Missing -> stringResource(R.string.conversation_image_missing, attachment.name)
                        AttachmentImage.Denied -> stringResource(R.string.conversation_image_denied, attachment.name)
                        AttachmentImage.SignInRequired -> stringResource(
                            if (onSignIn != null) R.string.conversation_image_sign_in
                            else R.string.conversation_image_connection_required,
                            attachment.name,
                        )
                        AttachmentImage.Retryable -> stringResource(R.string.conversation_image_network_error, attachment.name)
                        else -> stringResource(R.string.conversation_image_unavailable, attachment.name)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when {
                    failure == AttachmentImage.SignInRequired && onSignIn != null ->
                        OutlinedButton(onClick = onSignIn) { Text(stringResource(R.string.me_action_sign_in_again)) }
                    failure == AttachmentImage.Retryable || failure == AttachmentImage.SignInRequired ||
                        failure == AttachmentImage.Denied ->
                        OutlinedButton(onClick = { if (loadImage == null) onReconnect?.invoke() else attempt++ },
                            enabled = loadImage != null || onReconnect != null) {
                            Text(stringResource(R.string.conversation_image_retry))
                        }
                }
            }
            val deliverableId = attachment.deliverableId?.takeIf { it.isNotBlank() }
            if (failure == AttachmentImage.Missing && deliverableId != null && onOpenDeliverable != null) {
                InlineDeliverableCard(deliverableId, onOpenDeliverable, title = attachment.name)
            }
        }
    }
}

internal suspend fun decodeAttachmentPreview(bytes: ByteArray, target: IntSize): ImageBitmap? = withContext(Dispatchers.IO) {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return@withContext null
    var sample = 1
    while ((options.outWidth - 1) / sample >= target.width || (options.outHeight - 1) / sample >= target.height) {
        sample *= 2
    }
    options.inJustDecodeBounds = false
    options.inSampleSize = sample
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { bitmap ->
        bitmap.prepareToDraw()
        bitmap.asImageBitmap()
    }
}
