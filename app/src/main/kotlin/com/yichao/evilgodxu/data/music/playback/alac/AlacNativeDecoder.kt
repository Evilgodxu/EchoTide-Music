package com.yichao.evilgodxu.data.music.playback.alac

import com.yichao.evilgodxu.data.music.playback.audio.bitDepth
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.NativeCodec
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.nio.ByteBuffer

/**
 * ALAC 帧解码，解算在 native。
 *
 * 解码与 PCM 写出分两步：先拿到本帧样本数，调用方才能按精确长度准备输出缓冲。
 * 本类不做线程安全保证：实例由单个解码线程独占。
 */
internal class AlacNativeDecoder(internal val config: AlacSpecificConfig) : InProcessDecoder {

    override val decoderName: String = "echotide.alac.decoder"

    private val handle: Long = NativeCodec.createAlac(
        frameLength = config.frameLength,
        bitDepth = config.bitDepth,
        pb = config.pb,
        mb = config.mb,
        kb = config.kb,
        channelCount = config.channelCount,
    )

    override val channelCount: Int = config.channelCount

    override val sampleRate: Int = config.sampleRate

    /** 本次解码得到的每声道样本数 */
    override var sampleCount: Int = 0
        private set

    /** 解一帧；帧不完整或参数越界即抛异常 */
    override fun decode(data: ByteArray, length: Int) {
        val decoded = NativeCodec.decodeAlac(handle, data, length)
        if (decoded < 0) throw IllegalArgumentException(NativeCodec.describe(decoded))
        sampleCount = decoded
    }

    /** 一帧写成 [encoding] 后的字节数 */
    override fun frameByteCount(encoding: PcmEncoding): Int =
        sampleCount * config.channelCount * encoding.bytesPerSample

    /**
     * 把刚解出的这一帧交错写成 PCM，写入 out 的起始处。
     * out 须为直接缓冲且容量不小于 [frameByteCount]；返回写入字节数。
     */
    override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
        val written = NativeCodec.writePcmAlac(handle, out, encoding.ordinal)
        if (written < 0) throw IllegalArgumentException(NativeCodec.describe(written))
        return written
    }

    override fun close() {
        NativeCodec.destroyAlac(handle)
    }
}
