package com.yichao.evilgodxu.data.music.playback.resample

import java.nio.ByteBuffer

/**
 * 重采样核的 JNI 入口。
 *
 * 句柄即 native 对象的指针，由调用方持有；destroy 之后立即失效，不得再用。
 * 输入与输出缓冲都须为直接缓冲，且容量由调用方按帧数核对。
 */
internal object NativeResampler {

    init {
        System.loadLibrary("echotide_codec")
    }

    /** 建重采样核；系数表按相位行优先排布，返回 0 表示参数不受支持 */
    external fun create(
        coefficients: DoubleArray,
        phases: Int,
        taps: Int,
        sourceStep: Int,
        channels: Int,
    ): Long

    /**
     * 重采样一块交错 PCM，写出双精度交错样本。
     * 返回写出的帧数，负值为状态码。
     */
    external fun process(
        handle: Long,
        input: ByteBuffer,
        inputOffset: Int,
        frames: Int,
        encoding: Int,
        output: ByteBuffer,
        maxFrames: Int,
    ): Int

    /** 曲末补零吐尽滤波器尾部；只奏效一次 */
    external fun drain(handle: Long, output: ByteBuffer, maxFrames: Int): Int

    external fun reset(handle: Long)

    external fun destroy(handle: Long)
}
