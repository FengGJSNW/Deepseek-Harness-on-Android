package dev.deepseek.mobile

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.ln
import kotlin.random.Random
import org.json.JSONObject

internal fun captionImage(
    file: File,
    mime: String,
    enabled: Boolean,
    edge: Int,
    quality: Int,
): Pair<String, ByteArray> {
    if (!enabled) return mime to file.readBytes()
    val limit = edge.coerceIn(1, 4096)
    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, info)
    require(info.outWidth > 0 && info.outHeight > 0)
    var sample = 1
    fun dimension(size: Int) = (size.toLong() + sample - 1) / sample
    while (
        maxOf(dimension(info.outWidth), dimension(info.outHeight)) > limit.toLong() * 2 ||
            dimension(info.outWidth) * dimension(info.outHeight) > 4_194_304L
    ) {
        sample *= 2
    }
    val bitmap =
        requireNotNull(
            BitmapFactory.decodeFile(
                file.path,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ),
        )
    val scale = (limit.toDouble() / maxOf(bitmap.width, bitmap.height)).coerceAtMost(1.0)
    val sized =
        Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    try {
        val buffer = ByteArrayOutputStream()
        require(sized.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), buffer))
        return "image/jpeg" to buffer.toByteArray()
    } finally {
        if (sized !== bitmap) sized.recycle()
        bitmap.recycle()
    }
}

internal class ChatReplyPolicy(val store: ChatProfiles, val profile: JSONObject) {
    fun option(k: String) = store.text(profile, "platform_settings.segmented_reply." + k)

    fun parts(content: String): List<String> {
        if (
            !option("enable").toBoolean() ||
                content.length > option("words_count_threshold").toInt() ||
                content.length > 4096
        )
            return listOf(content)
        val clean = option("content_cleanup_rule").takeIf { it.isNotBlank() }?.toRegex()
        val split = option("regex").toRegex()
        val pieces = mutableListOf<String>()
        var start = 0
        for (match in split.findAll(content)) {
            if (match.value.isEmpty()) continue
            val end = match.range.last + 1
            pieces.add(content.substring(start, end))
            start = end
            if (pieces.size == 15) break
        }
        if (start < content.length) pieces.add(content.substring(start))
        return pieces
            .map { clean?.replace(it, "") ?: it }
            .filter(String::isNotBlank)
            .ifEmpty { listOf(content) }
    }

    fun pauseMillis(chars: Int): Long {
        if (!option("enable").toBoolean()) return 0
        if (option("interval_method") == "log")
            return (ln(1.0 + chars) * 400).toLong().coerceAtMost(10000)
        val range = option("interval").split(',').mapNotNull { it.trim().toDoubleOrNull() }
        val low = range.firstOrNull()?.coerceIn(0.0, 30.0) ?: 1.5
        val high = range.lastOrNull()?.coerceIn(low, 30.0) ?: low
        return ((low + (high - low) * Random.nextDouble()) * 1000).toLong()
    }
}
