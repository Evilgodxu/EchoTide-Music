package com.yichao.evilgodxu.data.music.playback.container

import com.yichao.evilgodxu.data.music.playback.audio.bitDepth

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
    Signed8(bytesPerSample = 1, bitsPerSample = 8),
    Signed16(bytesPerSample = 2, bitsPerSample = 16),
    Signed24(bytesPerSample = 3, bitsPerSample = 24),
    Signed32(bytesPerSample = 4, bitsPerSample = 32),
    Float32(bytesPerSample = 4, bitsPerSample = 32),
    Float64(bytesPerSample = 8, bitsPerSample = 64),
}

/** 未压缩 PCM 流规格；样本按声道交错，一帧含全部声道，[bigEndian] 标记多字节样本字节序 */
internal data class PcmStreamFormat(
    val sampleFormat: PcmSampleFormat,
    override val sampleRate: Int,
    override val channelCount: Int,
    val bigEndian: Boolean = false,
) : AudioStreamFormat {
    val frameSize: Int = sampleFormat.bytesPerSample * channelCount
}

/** AIFF-C 压缩类型：G.711 µ-law / A-law 与 64 样本一包的 IMA ADPCM */
internal enum class AiffCompression(val framesPerUnit: Int) {
    Ulaw(1),
    Alaw(1),
    Ima4(64);

    /** 每声道独立一块的 IMA4 包必须整包交付，g711 可按任意多帧切块 */
    val fixedPacket: Boolean get() = this == Ima4

    fun encodedBytesPerUnit(channelCount: Int): Int = when (this) {
        Ima4 -> IMA4_CHANNEL_BLOCK_BYTES * channelCount
        Ulaw, Alaw -> channelCount
    }

    fun availableFrames(soundBytes: Long, channelCount: Int): Long = when (this) {
        Ima4 -> soundBytes / encodedBytesPerUnit(channelCount) * framesPerUnit
        Ulaw, Alaw -> soundBytes / channelCount
    }

    fun encodedBytesForFrames(frameCount: Long, channelCount: Int): Long = when (this) {
        Ima4 -> ((frameCount + framesPerUnit - 1) / framesPerUnit) * encodedBytesPerUnit(channelCount)
        Ulaw, Alaw -> frameCount * channelCount
    }

    companion object {
        /** 每声道 IMA4 包：2 字节头 + 32 字节半字节流 */
        const val IMA4_CHANNEL_BLOCK_BYTES = 34
    }
}

/** AIFF-C 压缩码流规格，解码后统一输出 16 位有符号 PCM */
internal data class AiffCompressedStreamFormat(
    val compression: AiffCompression,
    override val sampleRate: Int,
    override val channelCount: Int,
) : AudioStreamFormat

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

/** APE（Monkey's Audio 3.99+）流规格，来自文件描述符与 APE 头 */
internal data class ApeStreamFormat(
    override val sampleRate: Int,
    override val channelCount: Int,
    val fileVersion: Int,
    val programVersion: Int,
    val compressionLevel: Int,
    val formatFlags: Int,
    val bitsPerSample: Int,
    val blocksPerFrame: Int,
    val finalFrameBlocks: Int,
    val totalFrames: Int,
    val totalSamples: Long,
    /** 寻址表给出的最大单帧字节数，供包缓冲与写出预分配 */
    val maxFrameBytes: Int,
) : AudioStreamFormat {
    val durationUs: Long
        get() = if (totalSamples > 0L) {
            AudioTime.samplesToDurationUs(totalSamples, sampleRate)
        } else {
            0L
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

/**
 * AAC 流规格：裸 ADTS 按 AAC LC 生成两字节 AudioSpecificConfig；
 * MP4 保留 esds 中的原始 ASC（可含显式 SBR/PS 等扩展字段）。
 * [audioObjectType] / [samplingFrequencyIndex] / [channelConfiguration] 为头部原始字段，
 * [sampleRate] / [channelCount] 为按 Media3 口径解析后的有效输出参数。
 */
internal data class AacStreamFormat(
    override val sampleRate: Int,
    override val channelCount: Int,
    val audioObjectType: Int,
    val samplingFrequencyIndex: Int,
    val channelConfiguration: Int,
    val rawAudioSpecificConfig: ByteArray? = null,
) : AudioStreamFormat {
    val audioSpecificConfig: ByteArray = rawAudioSpecificConfig ?: byteArrayOf(
        (((audioObjectType shl 3) and 0xF8) or ((samplingFrequencyIndex ushr 1) and 0x07)).toByte(),
        (((samplingFrequencyIndex shl 7) and 0x80) or ((channelConfiguration shl 3) and 0x78)).toByte(),
    )
}

/** AMR 流规格：窄带 8 kHz / 宽带 16 kHz，单声道，每帧固定 20 ms */
internal data class AmrStreamFormat(
    override val sampleRate: Int,
    override val channelCount: Int,
    val wideBand: Boolean,
) : AudioStreamFormat

/** Ogg Opus 流规格：解码输出固定 48 kHz，preSkip 为起始待丢弃样本数 */
internal data class OpusStreamFormat(
    override val sampleRate: Int,
    override val channelCount: Int,
    val preSkipSamples: Int,
    val inputSampleRate: Long,
    val outputGainQ8: Int,
    val mappingFamily: Int,
    val streamCount: Int,
    val coupledCount: Int,
    val channelMapping: List<Int> = emptyList(),
) : AudioStreamFormat {

    /** 按 RFC 7845 重建 OpusHead，供尚未接入的解码适配层使用 */
    fun toOpusHead(): ByteArray {
        val mappingBytes = if (mappingFamily == 0) 0 else 2 + channelMapping.size
        val head = ByteArray(OPUS_HEAD_FIXED_BYTES + mappingBytes)
        "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(head)
        head[8] = OPUS_HEAD_VERSION
        head[9] = channelCount.toByte()
        head[10] = (preSkipSamples and 0xFF).toByte()
        head[11] = ((preSkipSamples ushr 8) and 0xFF).toByte()
        head[12] = (inputSampleRate and 0xFF).toByte()
        head[13] = ((inputSampleRate ushr 8) and 0xFF).toByte()
        head[14] = ((inputSampleRate ushr 16) and 0xFF).toByte()
        head[15] = ((inputSampleRate ushr 24) and 0xFF).toByte()
        head[16] = (outputGainQ8 and 0xFF).toByte()
        head[17] = ((outputGainQ8 ushr 8) and 0xFF).toByte()
        head[18] = mappingFamily.toByte()
        if (mappingFamily != 0) {
            head[19] = streamCount.toByte()
            head[20] = coupledCount.toByte()
            channelMapping.forEachIndexed { index, value ->
                head[21 + index] = value.toByte()
            }
        }
        return head
    }

    private companion object {
        const val OPUS_HEAD_FIXED_BYTES = 19
        const val OPUS_HEAD_VERSION: Byte = 1
    }
}

/** ALAC 流规格，字段与 ALACSpecificConfig magic cookie 一一对应 */
internal data class AlacStreamFormat(
    override val sampleRate: Int,
    override val channelCount: Int,
    val frameLength: Int,
    val bitDepth: Int,
    val pb: Int,
    val mb: Int,
    val kb: Int,
    val maxFrameBytes: Int,
) : AudioStreamFormat

/** Ogg Vorbis 流规格；两块长来自 identification 头，解码初始化数据为原始 ident/setup 头 */
internal data class VorbisStreamFormat(
    override val sampleRate: Int,
    override val channelCount: Int,
    val blockSize0: Int,
    val blockSize1: Int,
    val bitrateMaximum: Int,
    val bitrateNominal: Int,
    val bitrateMinimum: Int,
    val identificationHeader: ByteArray,
    val setupHeader: ByteArray,
) : AudioStreamFormat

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
