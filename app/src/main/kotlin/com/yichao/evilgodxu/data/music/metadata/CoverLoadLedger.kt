package com.yichao.evilgodxu.data.music.metadata

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** 内存封面驻留规模：张数与占用字节 */
internal data class CoverCacheStats(val count: Int, val bytes: Int)

/**
 * 封面取图账本：进程启动以来的解码次数、耗时与内存命中次数
 * 采样窗口内的增量几乎恒为 0，只有累计值可读，故不留窗口口径
 */
internal object CoverLoadLedger {

    private val decodes = AtomicInteger()
    private val decodeNanos = AtomicLong()
    private val cacheHits = AtomicInteger()

    /** 一张封面解码完成，耗时含查系统缩略图与解码 */
    fun recordDecode(nanos: Long) {
        decodes.incrementAndGet()
        decodeNanos.addAndGet(nanos)
    }

    /** 同步命中内存缓存，未产生解码 */
    fun recordCacheHit() {
        cacheHits.incrementAndGet()
    }

    /** 累计值，只增不减 */
    fun snapshot(): Stats = Stats(
        decodes = decodes.get(),
        decodeNanos = decodeNanos.get(),
        cacheHits = cacheHits.get(),
    )

    data class Stats(val decodes: Int, val decodeNanos: Long, val cacheHits: Int) {
        /** 平均每张耗时（毫秒），无解码时为 0 */
        val millisPerDecode: Float
            get() = if (decodes <= 0) 0f else decodeNanos / 1e6f / decodes

        /** 内存命中率：命中占全部查询（命中与解码之和）的比例，无查询时为 0 */
        val hitRate: Float
            get() {
                val total = cacheHits + decodes
                return if (total <= 0) 0f else cacheHits.toFloat() / total
            }
    }
}
