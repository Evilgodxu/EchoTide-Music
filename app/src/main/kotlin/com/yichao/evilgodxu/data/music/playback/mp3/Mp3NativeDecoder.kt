package com.yichao.evilgodxu.data.music.playback.mp3

import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.NativeCodec
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.nio.ByteBuffer

/**
 * MP3 帧解码，解算在 native。
 *
 * 参数（采样率、声道数）来自容器，帧头每帧重新读并据此校验；不给 csd，MP3 也没有。
 * [decode] 支持在一段连续流里逐帧前进：用 [consumedBytes] 推进偏移即可。
 * 本类不做线程安全保证：实例由单个解码线程独占。
 */
internal class Mp3NativeDecoder(
    override val sampleRate: Int,
    override val channelCount: Int,
) : InProcessDecoder {

    override val decoderName: String = "echotide.mp3.decoder"

    private val handle: Long = NativeCodec.createMp3(sampleRate, channelCount)

    override var sampleCount: Int = 0
        private set

    /** 上一层 [decode] 实际消耗的字节数 */
    var consumedBytes: Int = 0
        private set

    override fun decode(data: ByteArray, length: Int) {
        decode(data, offset = 0, length = length)
    }

    /** 从 data 的 offset 开始解一帧，长度可以多给 */
    fun decode(data: ByteArray, offset: Int, length: Int) {
        val decoded = NativeCodec.decodeMp3(handle, data, offset, length)
        if (decoded < 0) throw IllegalArgumentException(NativeCodec.describe(decoded))
        sampleCount = decoded
        val consumed = NativeCodec.mp3ConsumedBytes(handle)
        if (consumed < 0) throw IllegalArgumentException(NativeCodec.describe(consumed))
        consumedBytes = consumed
    }

    override fun frameByteCount(encoding: PcmEncoding): Int =
        sampleCount * channelCount * encoding.bytesPerSample

    override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
        val written = NativeCodec.writePcmMp3(handle, out, encoding.ordinal)
        if (written < 0) throw IllegalArgumentException(NativeCodec.describe(written))
        return written
    }

    override fun close() {
        NativeCodec.destroyMp3(handle)
    }

    companion object {
        /** MPEG-1/2/2.5 的九个采样率；Layer III 最多双声道 */
        fun isSupported(sampleRate: Int, channelCount: Int): Boolean =
            channelCount in 1..2 && sampleRate in SUPPORTED_SAMPLE_RATES

        private val SUPPORTED_SAMPLE_RATES = setOf(
            8000, 11025, 12000,
            16000, 22050, 24000,
            32000, 44100, 48000,
        )
    }
}
