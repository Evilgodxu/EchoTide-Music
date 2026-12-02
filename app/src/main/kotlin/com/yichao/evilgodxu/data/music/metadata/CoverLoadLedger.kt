package com.yichao.evilgodxu.data.music.metadata

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** 内存封面驻留规模：张数与占用字节 */
internal data class CoverCacheStats(val count: Int, val bytes: Int) {
    companion object {
        val EMPTY = CoverCacheStats(count = 0, bytes = 0)

        fun combine(first: CoverCacheStats, second: CoverCacheStats): CoverCacheStats =
            CoverCacheStats(count = first.count + second.count, bytes = first.bytes + second.bytes)
    }
}

/**
 * 封面取图账本：窗口增量与全程累计各记一份
 * 窗口值说明当下预取有多快，累计均值才是并发行情的平均值，瞬时值会随单张抖动
 * 计数跨 IO 线程写入，只做累加，不做顺序保证
 */
internal object CoverLoadLedger {

    private val decodes = AtomicInteger()
    private val decodeNanos = AtomicLong()
    private val cacheHits = AtomicInteger()

    private val totalDecodes = AtomicInteger()
    private val totalDecodeNanos = AtomicLong()
    private val totalCacheHits = AtomicInteger()

    /** 一张封面解码完成，耗时含查系统缩略图与解码 */
    fun recordDecode(nanos: Long) {
        decodes.incrementAndGet()
        decodeNanos.addAndGet(nanos)
        totalDecodes.incrementAndGet()
        totalDecodeNanos.addAndGet(nanos)
    }

    /** 同步命中内存缓存，未产生解码 */
    fun recordCacheHit() {
        cacheHits.incrementAndGet()
        totalCacheHits.incrementAndGet()
    }

    /** 取走自上次以来的累计并清零 */
    fun drain(): Window = Window(
        decodes = decodes.getAndSet(0),
        decodeNanos = decodeNanos.getAndSet(0),
        cacheHits = cacheHits.getAndSet(0),
    )

    /** 进程启动以来的总量，只增不减 */
    fun lifetime(): Window = Window(
        decodes = totalDecodes.get(),
        decodeNanos = totalDecodeNanos.get(),
        cacheHits = totalCacheHits.get(),
    )

    /** 两次采样之间的增量；lifetime 复用同一结构 */
    data class Window(val decodes: Int, val decodeNanos: Long, val cacheHits: Int) {
        /** 平均每张耗时（毫秒），无解码时为 0 */
        val millisPerDecode: Float
            get() = if (decodes <= 0) 0f else decodeNanos / 1e6f / decodes
    }
}
