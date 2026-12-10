package com.yichao.evilgodxu.data.music.playback.pcm

import androidx.annotation.OptIn
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import kotlin.math.min

/**
 * 容器头的一次性顺序读游标：全程只 peek，不消费输入。
 *
 * 数据没到齐时返回 null，读方法据此让出控制权，等加载器补足数据后从头再走一遍；
 * 因此解析是幂等的，任意一次中断都不会留下半截状态。越过输入末尾直接判容器损坏，
 * 否则截断文件会让读取器在末尾无限重试。
 */
@OptIn(UnstableApi::class)
internal class PeekCursor(private val input: ExtractorInput) {

    init {
        input.resetPeekPosition()
    }

    /** 下一条待读字节的绝对偏移 */
    var position: Long = input.position
        private set

    /** 读够 length 字节；不足返回 null。peekFully 自身推进 peek 位置，不再额外前移 */
    fun readBytes(length: Int): ByteArray? {
        if (length <= 0) return ByteArray(0)
        requireLength(length.toLong())
        val bytes = ByteArray(length)
        if (!input.peekFully(bytes, 0, length, true)) return null
        position += length
        return bytes
    }

    /** 丢弃 length 字节，用于跨过不关心的块体 */
    fun skip(length: Long): Boolean {
        if (length <= 0) return true
        requireLength(length)
        var remaining = length
        while (remaining > 0) {
            val step = min(remaining, SKIP_STEP_BYTES.toLong()).toInt()
            if (!input.advancePeekPosition(step, true)) return false
            position += step
            remaining -= step
        }
        return true
    }

    /** 当前位置之后还有多少字节；输入长度未知时视为无限 */
    fun remainingBytes(): Long {
        val total = input.length
        return if (total < 0) Long.MAX_VALUE else (total - position).coerceAtLeast(0)
    }

    private fun requireLength(length: Long) {
        val total = input.length
        if (total >= 0 && position + length > total) {
            throw ParserException.createForMalformedContainer("容器头越过输入末尾", null)
        }
    }

    private companion object {
        const val SKIP_STEP_BYTES = 64 * 1024
    }
}
