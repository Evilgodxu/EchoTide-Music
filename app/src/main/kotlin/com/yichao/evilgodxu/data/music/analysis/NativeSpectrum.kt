package com.yichao.evilgodxu.data.music.analysis

/**
 * 原生频谱变换入口：一窗样本 → 各频带平均功率。
 *
 * 每个分析线程各自持有一份句柄（含位反转与变换用的连续缓冲），
 * 句柄只在同一线程内使用，用完必须 [destroy]。
 */
internal object NativeSpectrum {

    init {
        System.loadLibrary("echotide_spectrum")
    }

    /** 建句柄，窗数组长度须与变换长度一致；失败返回 0 */
    external fun create(window: FloatArray): Long

    /** 逐窗变换，out 的长度即频带数 */
    external fun analyse(handle: Long, samples: FloatArray, out: FloatArray)

    /** 逐列增量平均：pending += (frame - pending) * scale，两个数组等长 */
    external fun accumulate(pending: FloatArray, frame: FloatArray, scale: Float)

    /** 释放句柄 */
    external fun destroy(handle: Long)
}
