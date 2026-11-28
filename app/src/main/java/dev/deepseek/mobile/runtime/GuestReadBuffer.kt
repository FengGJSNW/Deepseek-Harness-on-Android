package dev.deepseek.mobile.runtime

/** Collects one bounded guest file without repeatedly copying the accumulated content. */
internal class GuestReadBuffer(private val maximum: Int) {
    private var data: ByteArray? = null
    var offset: Int = 0
        private set
    val complete: Boolean get() = data?.size == offset
    // Bound JSON/Base64 payloads to 512 KiB after the initial size discovery.
    val nextChunkSize: Int get() = if (data == null) 192 * 1024 else minOf(384 * 1024, data!!.size - offset)

    fun append(size: Long, chunk: ByteArray) {
        require(size in 0..maximum.toLong()) { "Guest file exceeds workspace quota" }
        val target = data ?: ByteArray(size.toInt()).also { data = it }
        check(size == target.size.toLong()) { "Guest file changed during export" }
        check(chunk.size <= target.size - offset) { "Guest export exceeds declared size" }
        check(chunk.isNotEmpty() || offset == target.size) { "Guest export stopped before EOF" }
        chunk.copyInto(target, offset)
        offset += chunk.size
    }

    fun bytes(): ByteArray {
        check(complete) { "Guest export stopped before EOF" }
        return checkNotNull(data)
    }
}
