package com.github.tvbox.osc.mobile.ext.ssh

/** A byte offset is shared by the live display and replay. UTF-8 and VT sequences can span SSH packets. */
internal class TerminalTranscript(private val capacity: Int = 512 * 1024) {
    private var data = ByteArray(0)
    var end = 0L
        private set
    val first get() = maxOf(0L, end - capacity)

    init { require(capacity > 0) }

    fun append(source: ByteArray, offset: Int, length: Int) {
        if (length == 0) return
        if (data.isEmpty()) data = ByteArray(capacity)
        val keep = minOf(capacity, length)
        val skip = length - keep
        val start = ((end + skip) % capacity).toInt()
        val untilWrap = minOf(keep, capacity - start)
        System.arraycopy(source, offset + skip, data, start, untilWrap)
        System.arraycopy(source, offset + skip + untilWrap, data, 0, keep - untilWrap)
        end += length
    }

    fun read(from: Long, until: Long = end): ByteArray {
        val offset = from.coerceIn(first, end)
        val length = (until.coerceIn(offset, end) - offset).toInt()
        if (length == 0) return ByteArray(0)
        val index = (offset % capacity).toInt()
        val firstPart = minOf(length, capacity - index)
        return ByteArray(length).also {
            System.arraycopy(data, index, it, 0, firstPart)
            System.arraycopy(data, 0, it, firstPart, length - firstPart)
        }
    }

    fun reset() {
        java.util.Arrays.fill(data, 0.toByte())
        end = 0L
        data = ByteArray(0)
    }
}
