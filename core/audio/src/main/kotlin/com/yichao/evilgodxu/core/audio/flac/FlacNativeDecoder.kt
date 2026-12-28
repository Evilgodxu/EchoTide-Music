package com.yichao.evilgodxu.core.audio.flac

import com.yichao.evilgodxu.core.audio.codec.InProcessDecoder
import com.yichao.evilgodxu.core.audio.codec.NativeCodec
import com.yichao.evilgodxu.core.audio.codec.PcmEncoding
import com.yichao.evilgodxu.core.common.CrashLogManager
import java.nio.ByteBuffer

/**
 * FLAC 帧解码，解算在 native。
 *
 * 与 ALAC 一样分两步：先解帧拿样本数，再按精确长度写 PCM。
 * [decode] 支持在一段连续流里逐帧前进：用 [consumedBytes] 推进偏移即可。
 * 本类不做线程安全保证：实例由单个解码线程独占。
 */
class FlacNativeDecoder(private val config: FlacSpecificConfig) : InProcessDecoder {

    override val decoderName: String = "echotide.flac.decoder"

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

    /** 上一次容错解码为对齐帧头跳过的字节数；整帧即坏时为整帧长度 */
    var skippedBytes: Int = 0
        private set

    /** 上一次容错解码的失败原因，供上层记日志 */
    var lastFailure: String? = null
        private set

    /** 跳过坏帧只报一次，连续损坏区间不刷屏 */
    private var skipReported: Boolean = false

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

    /**
     * 流式喂入用：解一帧并返回原始状态码，失败不抛。
     * 调用方靠状态码区分「帧跨在缓冲边界外」与「帧真的坏了」——前者只该续读。
     */
    fun tryDecode(data: ByteArray, offset: Int, length: Int): Int {
        val decoded = NativeCodec.decodeFlac(handle, data, offset, length)
        if (decoded <= 0) return decoded
        sampleCount = decoded
        val consumed = NativeCodec.flacConsumedBytes(handle)
        consumedBytes = if (consumed > 0) consumed else 0
        return decoded
    }

    /**
     * 容错解一帧：先按给定位置解，失败就跳到下一个有效帧头再解。
     * 一段里连一个可解帧都没有，就用上一帧的块长补静音，让时间轴继续往前走。
     */
    override fun decodeSkippingCorrupt(data: ByteArray, length: Int) {
        decodeSkippingCorrupt(data, offset = 0, length = length)
    }

    /**
     * 流式找帧，失败不抛也不补静音，原样把状态码交回。
     * 调用方据此区分「这一段根本不是音频」（例如长过读窗口的元数据块）与真的坏流。
     */
    fun tryDecodeResynced(data: ByteArray, offset: Int, length: Int): Int {
        val decoded = NativeCodec.decodeFlacResynced(handle, data, offset, length)
        skippedBytes = 0
        if (decoded <= 0) return decoded
        sampleCount = decoded
        consumedBytes = NativeCodec.flacConsumedBytes(handle).coerceAtLeast(0)
        skippedBytes = NativeCodec.flacSkippedBytes(handle)
        return decoded
    }

    /** 从 data 的 offset 起读 length 字节，容错规则同 [decodeSkippingCorrupt] */
    fun decodeSkippingCorrupt(data: ByteArray, offset: Int, length: Int) {
        sampleCount = 0
        consumedBytes = 0
        skippedBytes = 0
        lastFailure = null
        val decoded = NativeCodec.decodeFlacResynced(handle, data, offset, length)
        if (decoded > 0) {
            sampleCount = decoded
            consumedBytes = NativeCodec.flacConsumedBytes(handle)
            skippedBytes = NativeCodec.flacSkippedBytes(handle)
            reportSkipIfNeeded()
            return
        }
        val failure = NativeCodec.describe(decoded)
        val silence = NativeCodec.flacPrepareSilence(handle)
        lastFailure = failure
        skippedBytes = length
        if (silence <= 0) throw IllegalArgumentException("$failure，且没有可用的块长补静音")
        sampleCount = silence
        consumedBytes = length
        reportSkipIfNeeded()
    }

    /** 播放侧每个解码器实例只记一条跳过日志，损坏区间往往连着一片 */
    private fun reportSkipIfNeeded() {
        if (skipReported || skippedBytes <= 0) return
        skipReported = true
        CrashLogManager.logException(
            TAG,
            "FLAC 坏帧已跳过：${skippedBytes} 字节，${lastFailure ?: "已对齐到下一个帧头"}",
        )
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

    private companion object {
        const val TAG = "FlacNativeDecoder"
    }
}
