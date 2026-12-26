package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.container.RandomAccessSource
import java.nio.ByteBuffer
import kotlin.math.min

/** 内存字节源，可限制单次读取长度以模拟短读 */
internal class MemorySource(
    private val bytes: ByteArray,
    private val maxRead: Int = Int.MAX_VALUE,
) : RandomAccessSource {

    override val size: Long = bytes.size.toLong()

    var closed: Boolean = false
        private set

    override fun read(offset: Long, target: ByteBuffer, length: Int): Int {
        if (offset >= bytes.size) return 0
        val count = min(
            minOf(length.toLong(), bytes.size - offset).toInt(),
            maxRead,
        )
        target.put(bytes, offset.toInt(), count)
        return count
    }

    override fun close() {
        closed = true
    }
}