package dev.deepseek.mobile

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** Mobile budgets; not the server plugin's much larger desktop decoding settings. */
internal data class ChatVideoPolicy(
    val maxInputBytes: Long = 16L * 1024 * 1024,
    val maxCacheBytes: Long = 64L * 1024 * 1024,
    val cacheTtlMillis: Long = 60L * 60 * 1000,
    val maxCacheEntries: Int = 24,
    val maxDurationMillis: Long = 120_000,
    val maxInputPixels: Long = 1920L * 1080,
    val maxFrames: Int = 4,
    val maxFrameEdge: Int = 480,
    val maxFrameBytes: Int = 256 * 1024,
    val maxFramesBytes: Int = 768 * 1024,
    val samplingBudgetMillis: Long = 15_000,
) {
    init {
        require(maxInputBytes in 1..16L * 1024 * 1024)
        require(maxCacheBytes in maxInputBytes..64L * 1024 * 1024)
        require(cacheTtlMillis in 1..60L * 60 * 1000)
        require(maxCacheEntries in 1..24)
        require(maxDurationMillis in 1..120_000)
        require(maxInputPixels in 1..1920L * 1080)
        require(maxFrames in 1..4 && maxFrameEdge in 32..480)
        require(maxFrameBytes in 1..256 * 1024)
        require(maxFramesBytes in maxFrameBytes..768 * 1024)
        require(samplingBudgetMillis in 1..15_000)
    }

    fun checkInput(size: Long) {
        if (size <= 0) throw ChatVideoException("invalid_media", "视频文件为空。")
        if (size > maxInputBytes) {
            throw ChatVideoException("skipped_too_large", "视频超过手机大小限制，未继续处理。")
        }
    }

    fun frameTimes(durationMillis: Long): List<Long> {
        if (durationMillis <= 0) throw ChatVideoException("invalid_media", "无法读取视频时长。")
        if (durationMillis > maxDurationMillis) {
            throw ChatVideoException("skipped_too_long", "视频长于手机分析限制，未进行抽帧。")
        }
        val count = minOf(maxFrames, max(2, ceil(durationMillis / 10_000.0).toInt() + 1))
        if (count == 1) return listOf(0L)
        val end = (durationMillis - 250L).coerceAtLeast(0L)
        return (0 until count).map { end * it / (count - 1) }.distinct()
    }

    fun frameSize(width: Int, height: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0 || width.toLong() * height > maxInputPixels) {
            throw ChatVideoException("invalid_media", "视频分辨率无效或超过手机分析限制。")
        }
        val scale = minOf(1.0, maxFrameEdge.toDouble() / max(width, height))
        return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
    }
}

internal class ChatVideoException(val status: String, message: String) : IOException(message)

/** Bitmap.compress writes directly to this bounded sink, never an unbounded JPEG buffer. */
internal class ChatVideoFrameBuffer(private val limit: Int) : OutputStream() {
    private val bytes = ByteArrayOutputStream(minOf(limit, 16 * 1024))

    override fun write(value: Int) {
        checkCapacity(1)
        bytes.write(value)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset <= buffer.size - length)
        checkCapacity(length)
        bytes.write(buffer, offset, length)
    }

    private fun checkCapacity(extra: Int) {
        if (extra > limit - bytes.size()) {
            throw ChatVideoException("skipped_frame_budget", "抽帧图片超过手机内存预算。")
        }
    }

    fun toByteArray(): ByteArray = bytes.toByteArray()
}
