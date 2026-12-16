package com.yichao.evilgodxu.data.music.playback.container

/** 位置单位换算：哈希与整数分频统一走同一份取整口径，避免各格式各写一套 */
internal object AudioTime {
    const val MICROS_PER_SECOND = 1_000_000L

    /** 帧序号落到对应时间戳，向下取整到微秒 */
    fun samplesToDurationUs(samples: Long, sampleRate: Int): Long {
        if (sampleRate <= 0) return 0L
        return samples * MICROS_PER_SECOND / sampleRate
    }

    /** 请求时间对应的首个帧序号：时间戳不小于请求值，向上取整 */
    fun firstFrameAtOrAfter(timeUs: Long, sampleRate: Int): Long {
        if (sampleRate <= 0) return 0L
        if (timeUs <= 0L) return 0L
        return (timeUs * sampleRate + MICROS_PER_SECOND - 1) / MICROS_PER_SECOND
    }
}

/** 容器解出的音频编码规格 */
internal sealed interface AudioStreamFormat {
    val sampleRate: Int
    val channelCount: Int
}

/** 线性 PCM 样本格式，按每样本字节数与有效位宽描述 */
internal enum class PcmSampleFormat(
    val bytesPerSample: Int,
    val bitsPerSample: Int,
) {
    Unsigned8(bytesPerSample = 1, bitsPerSample = 8),
    Signed16(bytesPerSample = 2, bitsPerSample = 16),
    Signed24(bytesPerSample = 3, bitsPerSample = 24),
    Signed32(bytesPerSample = 4, bitsPerSample = 32),
    Float32(bytesPerSample = 4, bitsPerSample = 32),
    Float64(bytesPerSample = 8, bitsPerSample = 64),
}

/** 未压缩 PCM 流规格；样本按声道交错，一帧含全部声道 */
internal data class PcmStreamFormat(
    val sampleFormat: PcmSampleFormat,
    override val sampleRate: Int,
    override val channelCount: Int,
) : AudioStreamFormat {
    val frameSize: Int = sampleFormat.bytesPerSample * channelCount
}

/** FLAC 流规格，来自 STREAMINFO 块；totalSamples 为 0 表示未知 */
internal data class FlacStreamFormat(
    override val sampleRate: Int,
    override val channelCount: Int,
    val bitsPerSample: Int,
    val minBlockSize: Int,
    val maxBlockSize: Int,
    val minFrameSize: Int,
    val maxFrameSize: Int,
    val totalSamples: Long,
) : AudioStreamFormat {
    /** 总时长；样本总数未知时为 null */
    val durationUs: Long?
        get() = if (totalSamples > 0L) {
            AudioTime.samplesToDurationUs(totalSamples, sampleRate)
        } else {
            null
        }
}

internal enum class MpegVersion(val idBits: Int) {
    Mpeg1(idBits = 3),
    Mpeg2(idBits = 2),
    Mpeg25(idBits = 0),
}

internal enum class MpegLayer(val idBits: Int) {
    Layer1(idBits = 3),
    Layer2(idBits = 2),
    Layer3(idBits = 1),
}

/** MPEG 音频流规格；层与版本共同决定每帧样本数与帧长 */
internal data class Mp3StreamFormat(
    override val sampleRate: Int,
    override val channelCount: Int,
    val version: MpegVersion,
    val layer: MpegLayer,
    val samplesPerFrame: Int,
    val encoderDelay: Int = 0,
    val encoderPadding: Int = 0,
) : AudioStreamFormat

/** ADTS AAC 流规格：对象类型统一按 AAC LC 建 AudioSpecificConfig，HE-AAC 由解码核识别 SBR/PS */
internal data class AacStreamFormat(
    override val sampleRate: Int,
    override val channelCount: Int,
    val audioObjectType: Int,
    val samplingFrequencyIndex: Int,
    val channelConfiguration: Int,
) : AudioStreamFormat {
    val audioSpecificConfig: ByteArray = byteArrayOf(
        (((audioObjectType shl 3) and 0xF8) or ((samplingFrequencyIndex ushr 1) and 0x07)).toByte(),
        (((samplingFrequencyIndex shl 7) and 0x80) or ((channelConfiguration shl 3) and 0x78)).toByte(),
    )
}

/**
 * 解复用得到的一条音频流。
 *
 * [dataStartOffset] 与 [dataLengthBytes] 指向媒体载荷；[durationUs] 未知时为 null。
 * [encoderDelaySamples] / [encoderPaddingSamples] 来自容器元数据，供首尾样本裁剪使用。
 */
internal data class AudioStreamInfo(
    val format: AudioStreamFormat,
    val dataStartOffset: Long,
    val dataLengthBytes: Long,
    val durationUs: Long?,
    val encoderDelaySamples: Int = 0,
    val encoderPaddingSamples: Int = 0,
)
