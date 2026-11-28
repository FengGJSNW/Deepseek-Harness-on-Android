package dev.deepseek.mobile

import android.content.Context
import android.graphics.*
import android.net.Uri
import java.io.File
import java.io.InputStream

/**
 * A bounded local bitmap matching the chat list's group mosaic; no network on notification posting.
 */
internal fun chatNotificationAvatar(
    context: Context,
    name: String,
    image: File?,
    members: List<Pair<String, File?>> = emptyList(),
): Bitmap {
    fun decode(open: () -> InputStream?): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 256) sample *= 2
        open()?.use {
            BitmapFactory.decodeStream(
                it,
                null,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        }
    }
        .getOrNull()
    val result = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    fun tile(label: String, bitmap: Bitmap?, rect: RectF) {
        canvas.save()
        canvas.clipPath(Path().apply { addOval(rect, Path.Direction.CW) })
        paint.color = Color.rgb(83, 111, 147)
        canvas.drawRect(rect, paint)
        if (bitmap != null) {
            val edge = minOf(bitmap.width, bitmap.height)
            val left = (bitmap.width - edge) / 2
            val top = (bitmap.height - edge) / 2
            canvas.drawBitmap(bitmap, Rect(left, top, left + edge, top + edge), rect, paint)
        } else {
            paint.color = Color.WHITE
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = rect.width() * .44f
            val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2
            canvas.drawText(label.take(1).ifBlank { "聊" }, rect.centerX(), baseline, paint)
        }
        canvas.restore()
        bitmap?.recycle()
    }
    val picture = image?.takeIf { it.isFile }?.let { decode { it.inputStream() } }
    if (picture != null || members.isEmpty()) {
        tile(name, picture, RectF(0f, 0f, 128f, 128f))
    } else {
        canvas.clipPath(
            Path().apply { addRoundRect(RectF(0f, 0f, 128f, 128f), 25f, 25f, Path.Direction.CW) },
        )
        canvas.drawColor(Color.rgb(231, 232, 237))
        val accounts = members.take(9)
        val cols = if (accounts.size <= 1) 1 else if (accounts.size <= 4) 2 else 3
        val gap = 4.48f
        val size = (128 - gap * (cols + 1)) / cols
        val rows = accounts.chunked(cols)
        val startY = (128 - rows.size * size - (rows.size - 1) * gap) / 2
        rows.forEachIndexed { y, row ->
            val startX = (128 - row.size * size - (row.size - 1) * gap) / 2
            row.forEachIndexed { x, (label, file) ->
                val photo =
                    if (label == "\u0000user") {
                        val path = SettingsPreferences.avatar
                        if (path.isBlank()) null
                        else
                            decode {
                                if (path.startsWith("content:") || path.startsWith("file:"))
                                    context.contentResolver.openInputStream(Uri.parse(path))
                                else File(path).inputStream()
                            }
                    } else file?.takeIf { it.isFile }?.let { decode { it.inputStream() } }
                val left = startX + x * (size + gap)
                val top = startY + y * (size + gap)
                tile(
                    if (label == "\u0000user") SettingsPreferences.name else label,
                    photo,
                    RectF(left, top, left + size, top + size),
                )
            }
        }
    }
    return result
}

internal fun chatNotificationText(author: String, message: String): String =
    "${author.ifBlank { "user" }}: ${message.trim()}"
