package com.yichao.evilgodxu.data.music.playback.aac

import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.NativeCodec
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.nio.ByteBuffer

/**
 * AAC 访问单元解码，解算在 native（vendored FDK 解码核）。
 *
 * 一个输入缓冲是一帧：mp4 里是裸访问单元（参数由 csd 给出），裸 .aac 经容器读出来是
 * 带帧头的完整 ADTS 帧（由核自己同步，adtsHeaders 置位）。
 * 采样率与声道数以核内报告为准：HE-AAC 的 SBR 生效后采样率翻倍，PS 会把单声道核心
 * 还原成双声道，容器声明值都不作数。
 * 本类不做线程安全保证：实例由单个解码线程独占。
 */
internal class AacNativeDecoder(
    csd: ByteArray?,
    override val sampleRate: Int,
    private val declaredChannels: Int,
    /** 期望输出声道数，0 表示按码流原样输出；分析只要单声道时填 1，降混在核内做 */
    private val outputChannels: Int = 0,
    /** 交进来的是完整 ADTS 帧（带帧头）：裸 .aac 经容器读出来就是这个形状 */
    adtsHeaders: Boolean = false,
) : InProcessDecoder {

    override val decoderName: String = "echotide.aac.decoder"

    // 核内降混后输出声道数由这里决定；首帧之前还问不出来，先按构造值算
    override val channelCount: Int
        get() = actualChannelCount().takeIf { it > 0 }
            ?: if (outputChannels > 0) outputChannels else declaredChannels

    private val handle: Long =
        NativeCodec.createAac(csd, outputChannels, adtsHeaders).also {
            require(it != 0L) { "AAC 码流参数不受支持" }
        }

    override var sampleCount: Int = 0
        private set

    override fun decode(data: ByteArray, length: Int) {
        val decoded = NativeCodec.decodeAac(handle, data, 0, length)
        if (decoded < 0) throw IllegalArgumentException(NativeCodec.describe(decoded))
        sampleCount = decoded
    }

    /** 首帧之后核才知道实际输出参数；构造时用的是容器值 */
    fun actualSampleRate(): Int = NativeCodec.aacSampleRate(handle)

    fun actualChannelCount(): Int = NativeCodec.aacChannelCount(handle)

    // SBR 生效会翻倍：分析侧按这个值做归一并推进度
    override val outputSampleRate: Int
        get() = actualSampleRate().takeIf { it > 0 } ?: sampleRate

    /** 跳转或换流后清解码状态，避免上一段的窗与预测拖进来 */
    fun reset() {
        NativeCodec.resetAac(handle)
        sampleCount = 0
    }

    override fun frameByteCount(encoding: PcmEncoding): Int =
        sampleCount * channelCount * encoding.bytesPerSample

    override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
        val written = NativeCodec.writePcmAac(handle, out, encoding.ordinal)
        if (written < 0) throw IllegalArgumentException(NativeCodec.describe(written))
        return written
    }

    override fun close() {
        NativeCodec.destroyAac(handle)
    }
}