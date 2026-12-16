package com.yichao.evilgodxu.data.music.playback.extractor

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import java.nio.ByteBuffer

/**
 * 以顺序 [ExtractorInput] 为底层的随机读取源。
 *
 * 提取器输入只能向前推进，而容器层按绝对偏移访问：源以 [BLOCK_BYTES] 为块维护一份
 * 跨重定位保留的 LRU 块缓存，块内的回读与重放直接命中缓存；
 * 需要读取输入当前位置之前的块，或在打开/定位阶段跨越超过 [RELOCATE_THRESHOLD] 的大段跳读时，
 * 抛 [RedirectRequested]，由提取器转成 RESULT_SEEK 让加载器把数据源重新定位到目标块起点，
 * 再从头重试同一操作——每次重试至少新填充一个块，缓存使过程单调推进。
 */
@OptIn(UnstableApi::class)
internal class ExtractorInputSource(
    input: ExtractorInput,
    override val size: Long,
) : RandomAccessSource {

    private var input: ExtractorInput = input

    /** 输入当前已消费到的绝对偏移（块边界或 EOF） */
    private var inputPosition: Long = input.position

    /** 已填充的块：块起点偏移 → 块内容（末块可短于块长） */
    private val blocks = LinkedHashMap<Long, ByteArray>(INITIAL_BLOCKS, LOAD_FACTOR, true)
    private var cachedBytes: Int = 0

    /**
     * 是否允许在大段向前跳读时请求加载器重定位。
     * 打开与定位可从头重试，开启；正式流式读取时只在当前位置向前消费，不主动跳转。
     */
    var allowRelocate: Boolean = true

    /** 加载器重新打开数据源后，把源绑定到新的输入；已填充的块缓存保留用于重放 */
    fun bind(newInput: ExtractorInput) {
        input = newInput
        inputPosition = newInput.position
    }

    override fun read(offset: Long, target: ByteBuffer, length: Int): Int {
        require(offset >= 0L) { "读取偏移不能为负：$offset" }
        if (offset >= size || length <= 0 || target.remaining() <= 0) return 0
        var remaining = minOf(
            length.toLong(),
            target.remaining().toLong(),
            size - offset,
        ).toInt()
        var position = offset
        var total = 0
        while (remaining > 0) {
            val blockStart = position / BLOCK_BYTES * BLOCK_BYTES
            val block = blockAt(blockStart)
            if (block.isEmpty()) break
            val within = (position - blockStart).toInt()
            if (within >= block.size) break
            val count = minOf(remaining, block.size - within)
            target.put(block, within, count)
            position += count
            remaining -= count
            total += count
        }
        return total
    }

    private fun blockAt(blockStart: Long): ByteArray {
        blocks[blockStart]?.let { return it }
        if (blockStart < inputPosition) throw RedirectRequested(blockStart)
        val gap = blockStart - inputPosition
        if (gap > 0L) {
            if (allowRelocate && gap > RELOCATE_THRESHOLD) throw RedirectRequested(blockStart)
            skipInput(gap)
        }
        val expected = minOf(BLOCK_BYTES, size - blockStart).toInt()
        val data = ByteArray(expected)
        var filled = 0
        while (filled < expected) {
            val read = input.read(data, filled, expected - filled)
            if (read == C.RESULT_END_OF_INPUT || read <= 0) break
            filled += read
        }
        inputPosition += filled
        val block = if (filled == expected) data else data.copyOf(filled)
        blocks[blockStart] = block
        cachedBytes += block.size
        evictOverflow()
        return block
    }

    private fun skipInput(gap: Long) {
        var remaining = gap
        while (remaining > 0L) {
            val step = minOf(remaining, Int.MAX_VALUE.toLong()).toInt()
            input.skipFully(step)
            remaining -= step
        }
        inputPosition += gap
    }

    private fun evictOverflow() {
        val iterator = blocks.entries.iterator()
        while (cachedBytes > MAX_CACHED_BYTES && iterator.hasNext()) {
            val entry = iterator.next()
            cachedBytes -= entry.value.size
            iterator.remove()
        }
    }

    private companion object {
        /** 覆盖各容器扫描窗口（64 KiB）的块粒度 */
        const val BLOCK_BYTES = 64L * 1024L

        /** 大于该距离的向前跳读交给加载器重定位，避免为跳到远处而顺序消费中间数据 */
        const val RELOCATE_THRESHOLD = 64L * 1024L

        /** 块缓存上限：容纳打开、定位阶段的工作集，又不至于让长流播放占满内存 */
        const val MAX_CACHED_BYTES = 16 * 1024 * 1024

        const val INITIAL_BLOCKS = 32
        const val LOAD_FACTOR = 0.75f
    }
}

/** 容器层请求把输入重定位到 [offset] 所在块；提取器捕获后以 RESULT_SEEK 让加载器重新打开数据源 */
internal class RedirectRequested(val offset: Long) : RuntimeException("读取位置需要重定位到 $offset")