package com.lumenopen.lumenbox.app.ui

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.share.ShareReceiverActivity
import com.lumenopen.lumenbox.conversation.ExportMessage
import java.io.File

private const val WIDTH = 800
private const val MAX_HEIGHT = 14000
internal class ImageTooLong : Exception()

internal fun Context.messageImage(items: List<ExportMessage>, masked: Set<String>): Bitmap {
    val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 32f
        color = 0xff192332.toInt()
    }
    var height = 24
    val layouts = items.map { item ->
        val text = if (item.id in masked) getString(R.string.message_export_hidden) else item.text
        if (text.length > 50000) throw ImageTooLong()
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, body, WIDTH - 112)
            .setLineSpacing(5f, 1f).build()
        height += layout.height + 110
        if (height > MAX_HEIGHT) throw ImageTooLong()
        layout
    }
    val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 26f
        typeface = Typeface.DEFAULT_BOLD
    }
    val background = Paint(Paint.ANTI_ALIAS_FLAG)
    val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.WHITE)
    canvas.translate(0f, 24f)
    layouts.forEachIndexed { index, layout ->
        val person = items[index].kind == "person"
        background.color = if (person) 0xffedf4ff.toInt() else 0xfff5f6f8.toInt()
        label.color = if (person) 0xff245092.toInt() else 0xff445163.toInt()
        canvas.drawRoundRect(24f, 0f, WIDTH - 24f, layout.height + 86f, 24f, 24f, background)
        val role = if (person) R.string.conversation_role_user else R.string.conversation_role_agent
        canvas.drawText(getString(role), 56f, 44f, label)
        canvas.save()
        canvas.translate(56f, 60f)
        layout.draw(canvas)
        canvas.restore()
        canvas.translate(0f, layout.height + 110f)
    }
    return bitmap
}

internal fun Context.prepareMessageShare(image: Bitmap): Pair<File, Intent> {
    val directory = File(cacheDir, "message-images").apply { mkdirs() }
    directory.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 3600000L }?.forEach { it.delete() }
    val file = File.createTempFile("chat-", ".png", directory)
    try {
        file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            clipData = ClipData.newRawUri(null, uri)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return file to Intent.createChooser(send, null).apply {
            putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this@prepareMessageShare, ShareReceiverActivity::class.java)))
        }
    } catch (error: Exception) {
        file.delete()
        throw error
    }
}
