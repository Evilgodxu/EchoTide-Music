package com.yichao.evilgodxu.data.music.playback.flac

import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.NativeCodec
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.nio.ByteBuffer

/**
 * FLAC 帧解码，解算在 native。
 *
 * 与 ALAC 一样分两步：先解帧拿样本数，再按精确长度写 PCM。
 * [decode] 支持在一段连续流里逐帧前进：用 [consumedBytes] 推进偏移即可。
 * 本类不做线程安全保证：实例由单个解码线程独占。
 */
internal class FlacNativeDecoder(private val config: FlacSpecificConfig) : InProcessDecoder {

    private val handle: Long = NativeCodec.createFlac(
        sampleRate = config.sampleRate,
        channelCount = config.channelCount,
        bitsPerSample = config.bitsPerSample,
        maxBlockSize = config.maxBlockSize,
    )

    override val channelCount: Int = config.channelCount

    override val sampleRate: Int = config.sampleRate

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
        val decoded = NativeCodec.decodeFlac(handle, data, offset, length)
        if (decoded < 0) throw IllegalArgumentException(NativeCodec.describe(decoded))
        sampleCount = decoded
        val consumed = NativeCodec.flacConsumedBytes(handle)
        if (consumed < 0) throw IllegalArgumentException(NativeCodec.describe(consumed))
        consumedBytes = consumed
    }

    override fun frameByteCount(encoding: PcmEncoding): Int =
        sampleCount * channelCount * encoding.bytesPerSample

    override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
        val written = NativeCodec.writePcmFlac(handle, out, encoding.ordinal)
        if (written < 0) throw IllegalArgumentException(NativeCodec.describe(written))
        return written
    }

    override fun close() {
        NativeCodec.destroyFlac(handle)
    }
}
