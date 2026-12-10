package com.yichao.evilgodxu.data.music.playback.aac

import androidx.media3.common.util.UnstableApi
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.NativeCodec
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.nio.ByteBuffer

/** AAC-LC 帧解码，解算在 native。容器每帧交一个 raw_data_block（不含 ADTS 头）。 */
@UnstableApi
internal class AacNativeDecoder(private val config: AacSpecificConfig) : InProcessDecoder {

    private val handle: Long = NativeCodec.createAac(
        sampleRate = config.sampleRate,
        channelCount = config.channelCount,
    )

    override val channelCount: Int = config.channelCount

    override val sampleRate: Int = config.sampleRate

    override var sampleCount: Int = 0
        private set

    var consumedBytes: Int = 0
        private set

    override fun decode(data: ByteArray, length: Int) {
        decode(data, offset = 0, length = length)
    }

    fun decode(data: ByteArray, offset: Int, length: Int) {
        val decoded = NativeCodec.decodeAac(handle, data, offset, length)
        if (decoded < 0) throw IllegalArgumentException(NativeCodec.describe(decoded))
        sampleCount = decoded
        consumedBytes = length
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
