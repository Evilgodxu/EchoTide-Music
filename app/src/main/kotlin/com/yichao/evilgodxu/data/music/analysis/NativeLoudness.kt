package com.yichao.evilgodxu.data.music.analysis

import java.nio.ByteBuffer

/**
 * 原生响度计量入口：BS.1770-5 的 K 加权、滑窗门限与 4 倍过采样真峰值。
 *
 * 句柄由调用方持有，只在同一线程内喂数据；结果取完必须 [destroy]。
 * 直接缓冲按本机小端字节序解释，与 [PcmFormat] 的编码常量一致。
 */
internal object NativeLoudness {

    init {
        System.loadLibrary("echotide_spectrum")
    }

    /** 建计量现场；声道权重长度不足声道数时，余下声道按 1.0 计；失败返回 0 */
    external fun create(sampleRate: Int, channels: Int, weights: DoubleArray): Long

    /**
     * 消费一块直接缓冲里的交错 PCM。buffer 须为直接缓冲且按小端存放，
     * offset 为字节偏移，frames 为帧数（不含声道）。返回 false 表示此块未能送入。
     */
    external fun acceptPcm(
        handle: Long,
        buffer: ByteBuffer,
        offset: Int,
        frames: Int,
        encoding: Int,
    ): Boolean

    /** 取结果到 out[0..2]（响度 LUFS、增益 dB、真峰值）；无有效门限块返回 false */
    external fun result(handle: Long, out: DoubleArray): Boolean

    external fun destroy(handle: Long)
}