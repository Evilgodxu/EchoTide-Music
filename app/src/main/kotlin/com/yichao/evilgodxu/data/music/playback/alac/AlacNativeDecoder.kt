package com.yichao.evilgodxu.data.music.playback.alac

/**
 * 原生解码核。
 *
 * 参数与输出与 [AlacFrameDecoder] 完全一致，只是解算在 C++ 里做：
 * 样本解完即整体拷回 Kotlin 侧，PCM 落盘编码仍走 [AlacPcmEncoder]。
 * 本类不做线程安全保证：实例由单个解码线程独占。
 */
internal class AlacNativeDecoder(config: AlacSpecificConfig) : AlacCoreDecoder {

    private val handle: Long = AlacNative.create(
        frameLength = config.frameLength,
        bitDepth = config.bitDepth,
        pb = config.pb,
        mb = config.mb,
        kb = config.kb,
        channelCount = config.channelCount,
    )

    override val channelCount: Int = config.channelCount

    override val channels: Array<IntArray> =
        Array(config.channelCount) { IntArray(config.frameLength) }

    override var sampleCount: Int = 0
        private set

    override fun decode(data: ByteArray, length: Int) {
        val decoded = AlacNative.decode(handle, data, length)
        if (decoded < 0) throw IllegalArgumentException(describe(decoded))
        sampleCount = decoded
        for (index in channels.indices) {
            AlacNative.copyChannel(handle, index, channels[index], decoded)
        }
    }

    override fun close() {
        AlacNative.destroy(handle)
    }

    /** 负返回码与 Kotlin 实现的拒绝条件一一对应 */
    private fun describe(status: Int): String = when (status) {
        STATUS_EMPTY_FRAME -> "空样本"
        STATUS_STREAM_TRUNCATED -> "位流在解出全部声道之前结束"
        STATUS_UNSUPPORTED_ELEMENT -> "不支持的语法元素"
        STATUS_ILLEGAL_SHIFT_BYTES -> "附加低位字节数非法"
        STATUS_SAMPLE_COUNT_OUT_OF_RANGE -> "样本数超出帧长"
        STATUS_CHANNEL_BITS_OUT_OF_RANGE -> "源码字宽超出实现范围"
        STATUS_PREDICTOR_ORDER_TOO_LARGE -> "预测阶数不小于本元素样本数"
        STATUS_ZERO_DENOMINATOR_SHIFT -> "系数定点小数位数为 0"
        STATUS_ZERO_RUN_OVERFLOW -> "零游程越过帧尾"
        else -> "ALAC 帧解码失败（$status）"
    }

    private companion object {
        const val STATUS_EMPTY_FRAME = -1
        const val STATUS_STREAM_TRUNCATED = -2
        const val STATUS_UNSUPPORTED_ELEMENT = -3
        const val STATUS_ILLEGAL_SHIFT_BYTES = -4
        const val STATUS_SAMPLE_COUNT_OUT_OF_RANGE = -5
        const val STATUS_CHANNEL_BITS_OUT_OF_RANGE = -6
        const val STATUS_PREDICTOR_ORDER_TOO_LARGE = -7
        const val STATUS_ZERO_DENOMINATOR_SHIFT = -8
        const val STATUS_ZERO_RUN_OVERFLOW = -9
    }
}

/** 只做句柄搬运，解码逻辑全在 native */
private object AlacNative {

    init {
        System.loadLibrary("echotide_alac")
    }

    /** 建解码核；返回句柄 */
    external fun create(
        frameLength: Int,
        bitDepth: Int,
        pb: Int,
        mb: Int,
        kb: Int,
        channelCount: Int,
    ): Long

    /** 解一帧，返回样本数；为负即失败码 */
    external fun decode(handle: Long, data: ByteArray, length: Int): Int

    /** 把单个声道的样本拷入 out 的前 count 个位置 */
    external fun copyChannel(handle: Long, index: Int, out: IntArray, count: Int)

    external fun destroy(handle: Long)
}
