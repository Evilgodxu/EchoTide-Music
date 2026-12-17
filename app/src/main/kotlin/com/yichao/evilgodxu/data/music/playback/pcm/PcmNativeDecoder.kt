package com.yichao.evilgodxu.data.music.playback.pcm

import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.NativeCodec
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.AiffCompressedStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AiffCompression
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import java.nio.ByteBuffer

/**
 * 线性 PCM 与 AIFF-C 压缩码流的进程内解码器（原生核在 echotide_codec/pcm）。
 *
 * 字节序/位深转换与 G.711 查表、IMA4 块解码全在核内完成，Kotlin 只搬字节与句柄；
 * IMA4 一次可喂入多个 34 字节/声道的包，减少容器与回调次数。
 */
internal class PcmNativeDecoder private constructor(
    override val channelCount: Int,
    override val sampleRate: Int,
    private val sourceFormat: Int,
) : InProcessDecoder {

    override val decoderName: String =
        if (sourceFormat >= G711_ULAW) "echotide.aiff.decoder" else "echotide.pcm.decoder"

    private val handle: Long = NativeCodec.createPcmCore(sourceFormat, channelCount).also {
        require(it != 0L) { "无法创建 PCM 解码核：format=$sourceFormat channels=$channelCount" }
    }

    override var sampleCount: Int = 0
        private set

    override fun decode(data: ByteArray, length: Int) {
        require(length in 0..data.size) { "解码长度非法：$length" }
        if (sourceFormat == IMA4) {
            val blockBytes = AiffCompression.IMA4_CHANNEL_BLOCK_BYTES * channelCount
            require(length >= blockBytes) { "IMA4 包长度不足：$length < $blockBytes" }
        }
        val decoded = NativeCodec.decodePcmCore(handle, data, length)
        if (decoded < 0) throw IllegalArgumentException(NativeCodec.describe(decoded))
        sampleCount = decoded
    }

    override fun frameByteCount(encoding: PcmEncoding): Int =
        sampleCount * channelCount * encoding.bytesPerSample

    override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
        val written = NativeCodec.writePcmCore(handle, out, encoding.ordinal)
        if (written < 0) throw IllegalStateException(NativeCodec.describe(written))
        return written
    }

    override fun close() {
        NativeCodec.destroyPcmCore(handle)
    }

    companion object {
        private const val PCM_8 = 0
        private const val PCM_8_SIGNED = 1
        private const val PCM_16 = 2
        private const val PCM_16_BIG = 3
        private const val PCM_24 = 4
        private const val PCM_24_BIG = 5
        private const val PCM_32 = 6
        private const val PCM_32_BIG = 7
        private const val PCM_FLOAT = 8
        private const val PCM_FLOAT_BIG = 9
        private const val PCM_DOUBLE = 10
        private const val PCM_DOUBLE_BIG = 11
        private const val G711_ULAW = 12
        private const val G711_ALAW = 13
        private const val IMA4 = 14

        fun forLinear(format: PcmStreamFormat): PcmNativeDecoder = PcmNativeDecoder(
            channelCount = format.channelCount,
            sampleRate = format.sampleRate,
            sourceFormat = linearSourceFormat(format.sampleFormat, format.bigEndian),
        )

        fun forCompressed(format: AiffCompressedStreamFormat): PcmNativeDecoder = PcmNativeDecoder(
            channelCount = format.channelCount,
            sampleRate = format.sampleRate,
            sourceFormat = when (format.compression) {
                AiffCompression.Ulaw -> G711_ULAW
                AiffCompression.Alaw -> G711_ALAW
                AiffCompression.Ima4 -> IMA4
            },
        )

        private fun linearSourceFormat(sampleFormat: PcmSampleFormat, bigEndian: Boolean): Int =
            when (sampleFormat) {
                PcmSampleFormat.Unsigned8 -> PCM_8
                PcmSampleFormat.Signed8 -> PCM_8_SIGNED
                PcmSampleFormat.Signed16 -> if (bigEndian) PCM_16_BIG else PCM_16
                PcmSampleFormat.Signed24 -> if (bigEndian) PCM_24_BIG else PCM_24
                PcmSampleFormat.Signed32 -> if (bigEndian) PCM_32_BIG else PCM_32
                PcmSampleFormat.Float32 -> if (bigEndian) PCM_FLOAT_BIG else PCM_FLOAT
                PcmSampleFormat.Float64 -> if (bigEndian) PCM_DOUBLE_BIG else PCM_DOUBLE
            }
    }
}