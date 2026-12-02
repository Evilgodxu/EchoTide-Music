package com.yichao.evilgodxu.data.music.playback

import java.util.concurrent.atomic.AtomicLong

/**
 * 当前承接写出的路径与两端口径，由 sink 在配置时登记。
 * 端到端排查时，解码格式与写出编码是否一致就是排布能否直送的依据。
 */
internal data class OutputPathSnapshot(
    /** 独占绕开混音器直送设备 */
    val exclusive: Boolean,
    val decodedRate: Int,
    val decodedChannels: Int,
    /** 解码输出编码，AudioFormat 常量 */
    val decodedEncoding: Int,
    /** 实际写出编码，与解码不同即经过转换 */
    val writtenEncoding: Int,
)

/**
 * 输出链路账本：缓冲水位与欠载只进这里，监控按需读取。
 * 写入来自播放线程，读在界面线程，逐项 volatile 即可，不做顺序保证。
 */
internal object AudioChainLedger {

    /** 当前路径，null 为输出未建立 */
    @Volatile
    var path: OutputPathSnapshot? = null
        private set

    /** 环内已写未播的时长，-1 为取不到 */
    @Volatile
    var bufferedMs: Long = -1
        private set

    /** 环容量时长，-1 为取不到 */
    @Volatile
    var capacityMs: Long = -1
        private set

    /** 距上次接纳写入的间隔，欠载时即为断供时长 */
    @Volatile
    var lastFeedAgoMs: Long = -1
        private set

    /** 最近一次欠载发生时的水位与断供时长 */
    @Volatile
    var lastUnderrunBufferMs: Long = -1
        private set

    @Volatile
    var lastUnderrunFeedAgoMs: Long = -1
        private set

    private val underruns = AtomicLong()

    /** 换路或重建时登记；旧水位随之作废，避免沿用上一条路径的读数 */
    fun recordPath(snapshot: OutputPathSnapshot?) {
        path = snapshot
        bufferedMs = -1
        capacityMs = -1
        lastFeedAgoMs = -1
    }

    fun recordBuffer(bufferedMs: Long, capacityMs: Long, feedAgoMs: Long) {
        this.bufferedMs = bufferedMs.coerceAtLeast(0)
        this.capacityMs = capacityMs
        this.lastFeedAgoMs = feedAgoMs.coerceAtLeast(0)
    }

    /** 同一上报点可能一次补报多次欠载 */
    fun recordUnderrun(delta: Long, bufferMs: Long, feedAgoMs: Long) {
        if (delta <= 0) return
        underruns.addAndGet(delta)
        lastUnderrunBufferMs = bufferMs
        lastUnderrunFeedAgoMs = feedAgoMs
    }

    fun underruns(): Long = underruns.get()
}
