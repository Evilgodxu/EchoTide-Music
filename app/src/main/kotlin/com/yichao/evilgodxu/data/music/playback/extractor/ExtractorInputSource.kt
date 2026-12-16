package com.yichao.evilgodxu.data.music.playback.extractor

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import java.nio.ByteBuffer

/**
 * 以顺序 [ExtractorInput] 为底层的随机读取源。
 *
 * 提取器输入只能向前推进，而容器层会在自己的扫描窗口内反复回读：
 * 源保留最近 [CACHE_BYTES] 字节的滑动缓存，窗口内的回读直接命中缓存；
 * 只有需要回到缓存起点之前时才抛 [RewindRequested]，由提取器转成 RESULT_SEEK 让加载器重新定位。
 */
@OptIn(UnstableApi::class)
internal class ExtractorInputSource(
    input: ExtractorInput,
    override val size: Long,
) : RandomAccessSource {

    private var input: ExtractorInput = input
    private val cache: ByteArray = ByteArray(CACHE_BYTES)

    /** 缓存首字节在源内的绝对偏移 */
    private var cacheStart: Long = input.position

    /** 缓存内有效字节数；输入消费位置恒等于 cacheStart + cacheLength */
    private var cacheLength: Int = 0

    /** 加载器重新打开数据源后，把源绑定到新的输入并丢弃旧缓存 */
    fun bind(newInput: ExtractorInput) {
        input = newInput
        resetCache(newInput.position)
    }

    override fun read(offset: Long, target: ByteBuffer, length: Int): Int {
        require(offset >= 0L) { "读取偏移不能为负：$offset" }
        if (offset < cacheStart) throw RewindRequested(offset)
        if (offset >= size) return 0
        if (offset - cacheStart >= CACHE_BYTES) {
            // 向前跳过超出缓存窗口的距离，直接让输入消费掉中间字节
            advanceInputTo(offset)
            resetCache(offset)
        }
        val cacheOffset = offset - cacheStart
        val allowed = minOf(
            length.toLong(),
            target.remaining().toLong(),
            size - offset,
            CACHE_BYTES - cacheOffset,
        ).toInt()
        if (allowed <= 0) return 0
        fillCacheUntil(offset + allowed)
        val available = (cacheStart + cacheLength - offset).toInt()
        val count = minOf(allowed, available)
        if (count <= 0) return 0
        target.put(cache, cacheOffset.toInt(), count)
        return count
    }

    private fun resetCache(newStart: Long) {
        cacheStart = newStart
        cacheLength = 0
    }

    private fun advanceInputTo(offset: Long) {
        var remaining = offset - (cacheStart + cacheLength)
        while (remaining > 0L) {
            val step = minOf(remaining, Int.MAX_VALUE.toLong()).toInt()
            input.skipFully(step)
            remaining -= step
        }
    }

    private fun fillCacheUntil(targetEnd: Long) {
        while (cacheStart + cacheLength < targetEnd) {
            val space = CACHE_BYTES - cacheLength
            if (space <= 0) return
            val maxBytes = minOf(space.toLong(), size - (cacheStart + cacheLength)).toInt()
            if (maxBytes <= 0) return
            val read = input.read(cache, cacheLength, maxBytes)
            if (read <= 0) return
            cacheLength += read
        }
    }

    private companion object {
        /** 覆盖各容器扫描窗口（64 KiB）并留出回读余量 */
        const val CACHE_BYTES = 256 * 1024
    }
}

/** 容器层请求回退；提取器捕获后以 RESULT_SEEK 让加载器重新在 [offset] 打开数据源 */
internal class RewindRequested(val offset: Long) : RuntimeException("读取位置需要回退到 $offset")