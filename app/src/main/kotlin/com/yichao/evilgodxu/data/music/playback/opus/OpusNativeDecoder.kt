package com.yichao.evilgodxu.data.music.playback.opus

import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.NativeCodec
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.nio.ByteBuffer

/**
 * Opus 包解码，解算在 native。
 *
 * 一个输入缓冲是一个完整的 Opus 包（可含多帧）；解码核输出固定 48 kHz。
 * 预跳过与输出增益在 native 内处理，这里拿到的就是可直接播放的样本。
 * 本类不做线程安全保证：实例由单个解码线程独占。
 *
 * 支持边界：48 kHz、单流 1–2 声道、映射族 0/1；不支持多流（3–8 声道）、
 * 自定界分帧（self-delimited）与 QEXT 扩展；不开启 FEC 解码，
 * 丢包一律走 conceal() 的外推通路。
 */
internal class OpusNativeDecoder(
    streamChannels: Int,
    override val sampleRate: Int = OUTPUT_SAMPLE_RATE,
    csd: ByteArray,
    outputChannels: Int = 0,
) : InProcessDecoder {

    override val decoderName: String = "echotide.opus.decoder"

    /** 实际输出声道数：分析路径可请求单声道，播放路径跟随码流 */
    override val channelCount: Int =
        if (outputChannels in 1..2) outputChannels else streamChannels

    private val handle: Long =
        NativeCodec.createOpus(csd, streamChannels, outputChannels).also {
            require(it != 0L) { "Opus 头部不受支持" }
        }

    override var sampleCount: Int = 0
        private set

    override fun decode(data: ByteArray, length: Int) {
        decode(data, offset = 0, length = length)
    }

    /** 从 data 的 offset 起解一个包；length 是本包字节数 */
    fun decode(data: ByteArray, offset: Int, length: Int) {
        val decoded = NativeCodec.decodeOpus(handle, data, offset, length)
        if (decoded < 0) throw IllegalArgumentException(NativeCodec.describe(decoded))
        sampleCount = decoded
    }

    /**
     * 丢包隐藏：按 frameSamples 补齐这段时间的外推样本，时间轴照常推进。
     * 与 libopus 的 opus_decode(NULL) 同语义，调用方要多少补多少。
     */
    fun conceal(frameSamples: Int) {
        val decoded = NativeCodec.concealOpus(handle, frameSamples)
        if (decoded < 0) throw IllegalArgumentException(NativeCodec.describe(decoded))
        sampleCount = decoded
    }

    override fun frameByteCount(encoding: PcmEncoding): Int =
        sampleCount * channelCount * encoding.bytesPerSample

    override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
        val written = NativeCodec.writePcmOpus(handle, out, encoding.ordinal)
        if (written < 0) throw IllegalArgumentException(NativeCodec.describe(written))
        return written
    }

    override fun close() {
        NativeCodec.destroyOpus(handle)
    }

    companion object {
        /** 解码核固定输出 48 kHz；Opus 的 TOC 与采样率无关 */
        const val OUTPUT_SAMPLE_RATE = 48_000

        /** 支持单流 1–2 声道、映射族 0/1（恒等映射） */
        fun isSupported(channelCount: Int, csd: ByteArray): Boolean =
            channelCount in 1..2 && OpusSpecificConfig.parse(csd) != null
    }
}
