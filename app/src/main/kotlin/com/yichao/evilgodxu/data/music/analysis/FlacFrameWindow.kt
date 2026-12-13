package com.yichao.evilgodxu.data.music.analysis

import java.io.InputStream

/**
 * 按窗口读文件的缓冲，供原生 FLAC 核逐帧消费。
 *
 * 一帧可能比剩余窗口长，此时不能当成坏帧丢掉，只能续读后重试；
 * 所以窗口要在「帧跨在边界上」时能原地扩容，而不是重新定位。
 * 对外只有 [buffer] / [start] / [available] 三个只读视图和两个动作：
 * [refill] 续读、[consume] 前进，其余状态由本类自己维持。
 */
internal class FlacFrameWindow(
    private val input: InputStream,
    initialBytes: Int = INITIAL_BYTES,
    private val maxBytes: Int = MAX_BYTES,
) {

    var buffer: ByteArray = ByteArray(initialBytes)
        private set

    /** 当前帧在 [buffer] 里的起点 */
    var start: Int = 0
        private set

    /** [buffer] 里有效数据的终点 */
    var end: Int = 0
        private set

    var eof: Boolean = false
        private set

    val available: Int get() = end - start

    /**
     * 把未消费的余量挪到头部并续读，直到够 [refillBytes] 或读到文件尾。
     * 返回窗口里是否还有字节。
     */
    fun refill(refillBytes: Int = REFILL_BYTES): Boolean {
        compact()
        while (!eof && available < refillBytes) {
            // 余量已经顶到窗口末尾时必须先扩窗，否则读不进来
            if (end == buffer.size && !grow()) break
            val read = input.read(buffer, end, buffer.size - end)
            if (read < 0) {
                eof = true
                break
            }
            // 非阻塞流的 0 读不作数，直接退出等下一次调用，避免空转
            if (read == 0) break
            end += read
        }
        return available > 0
    }

    /** 丢掉已消费字节，把余量挪到数组头部 */
    fun compact() {
        if (start == 0) return
        val keep = end - start
        if (keep > 0) System.arraycopy(buffer, start, buffer, 0, keep)
        start = 0
        end = keep
    }

    /** 帧比整个窗口还长时原地扩容；到上限返回 false */
    fun grow(): Boolean {
        if (buffer.size >= maxBytes) return false
        buffer = buffer.copyOf(minOf(buffer.size * 2, maxBytes))
        return true
    }

    fun consume(bytes: Int) {
        start = (start + bytes).coerceIn(start, end)
    }

    companion object {
        /** 起始窗口 1 MB，远大于任何一帧 */
        const val INITIAL_BYTES = 1 shl 20
        /** 每次续读至少凑到这个量，摊薄调用开销 */
        const val REFILL_BYTES = 1 shl 19
        /** 上限 16 MB，正常流永远用不到 */
        const val MAX_BYTES = 16 shl 20
    }
}
