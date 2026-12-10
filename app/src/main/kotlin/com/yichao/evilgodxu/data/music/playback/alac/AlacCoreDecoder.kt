package com.yichao.evilgodxu.data.music.playback.alac

import java.io.Closeable

/**
 * 帧解码核的统一形状。
 * 播放与分析两路都按此取样本，实现可换而调用侧不问来源。
 */
internal interface AlacCoreDecoder : Closeable {

    val channelCount: Int

    /** 本次解码得到的每声道样本数 */
    val sampleCount: Int

    /** 逐声道样本缓冲，有效长度见 sampleCount */
    val channels: Array<IntArray>

    /** 解一帧；length 为本帧在 data 中的字节数，失败抛 [IllegalArgumentException] */
    fun decode(data: ByteArray, length: Int)

    /** 无线程与跨帧状态，无资源需释放 */
    override fun close() = Unit
}
