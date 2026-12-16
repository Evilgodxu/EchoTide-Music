package com.yichao.evilgodxu.data.music.playback.extractor

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AmrStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MpegLayer
import com.yichao.evilgodxu.data.music.playback.container.OpusStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.VorbisStreamFormat

/**
 * 容器层音频规格到 Media3 [Format] 的映射。
 *
 * 初始化数据与 Media3 各提取器交给解码器的形态保持一致：
 * FLAC 为 fLaC 标记 + STREAMINFO 块，ALAC 为 24 字节 magic cookie，
 * Opus 为重建的 OpusHead，Vorbis 为 ident/setup 头，AAC 为 AudioSpecificConfig。
 */
@OptIn(UnstableApi::class)
internal fun media3FormatOf(info: AudioStreamInfo): Format {
    val format = info.format
    val builder = Format.Builder()
        .setChannelCount(format.channelCount)
        .setSampleRate(format.sampleRate)
        .setEncoderDelay(info.encoderDelaySamples)
        .setEncoderPadding(info.encoderPaddingSamples)
    when (format) {
        is PcmStreamFormat -> builder
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(pcmEncodingOf(format.sampleFormat))
            .setMaxInputSize(PCM_MAX_INPUT_BYTES)
            .setAverageBitrate(format.sampleRate * format.frameSize * BITS_PER_BYTE)

        is FlacStreamFormat -> {
            builder
                .setSampleMimeType(MimeTypes.AUDIO_FLAC)
                .setPcmEncoding(flacPcmEncodingOf(format.bitsPerSample))
                .setInitializationData(listOf(flacMarkerAndStreamInfo(format)))
            if (format.maxFrameSize > 0) builder.setMaxInputSize(format.maxFrameSize)
        }

        is Mp3StreamFormat -> builder
            .setSampleMimeType(mp3MimeTypeOf(format.layer))
            .setMaxInputSize(MP3_MAX_INPUT_BYTES)

        is AacStreamFormat -> builder
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setInitializationData(listOf(format.audioSpecificConfig))

        is AlacStreamFormat -> builder
            .setSampleMimeType(MimeTypes.AUDIO_ALAC)
            .setInitializationData(listOf(alacMagicCookie(format)))
            .setMaxInputSize(format.maxFrameBytes)

        is OpusStreamFormat -> builder
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setInitializationData(listOf(format.toOpusHead()))
            .setMaxInputSize(OPUS_MAX_PACKET_BYTES)

        is VorbisStreamFormat -> builder
            .setSampleMimeType(MimeTypes.AUDIO_VORBIS)
            .setInitializationData(listOf(format.identificationHeader, format.setupHeader))

        is AmrStreamFormat -> {
            val sampleMimeType = if (format.wideBand) MimeTypes.AUDIO_AMR_WB else MimeTypes.AUDIO_AMR_NB
            // 与 Media3 AmrExtractor 一致：窄带容器类型为 audio/amr，宽带为 audio/amr-wb
            val containerMimeType = if (format.wideBand) MimeTypes.AUDIO_AMR_WB else MimeTypes.AUDIO_AMR
            builder
                .setSampleMimeType(sampleMimeType)
                .setContainerMimeType(containerMimeType)
                .setMaxInputSize(if (format.wideBand) AMR_WB_MAX_FRAME_BYTES else AMR_NB_MAX_FRAME_BYTES)
        }
    }
    return builder.build()
}

/**
 * 单包缓冲容量：必须容纳解复用器可能交付的最大一包（一帧）。
 * 与各容器规格的帧长上限对应；未知上限按常见帧长预留。
 */
internal fun packetCapacityOf(format: AudioStreamFormat): Int = when (format) {
    is PcmStreamFormat -> PCM_CHUNK_BYTES
    is FlacStreamFormat -> flacFrameCapacity(format)
    is Mp3StreamFormat -> 8 * 1024
    is AacStreamFormat -> ADTS_MAX_FRAME_BYTES
    is AlacStreamFormat -> format.maxFrameBytes.coerceAtLeast(ALAC_MIN_BUFFER_BYTES)
    is OpusStreamFormat -> OPUS_MAX_PACKET_BYTES
    is VorbisStreamFormat -> VORBIS_MAX_PACKET_BYTES
    is AmrStreamFormat -> AMR_WB_MAX_FRAME_BYTES
}

/** PCM 每包切块上限，与既有 WAV 提取器保持一致 */
private const val PCM_CHUNK_BYTES = 64 * 1024
private const val PCM_MAX_INPUT_BYTES = 64 * 1024

private const val BITS_PER_BYTE = 8

/** Media3 `MpegAudioUtil.MAX_FRAME_SIZE_BYTES` */
private const val MP3_MAX_INPUT_BYTES = 4096

/** ADTS 帧长字段为 13 位（上限 8191 字节），按 8 KiB 预留 */
private const val ADTS_MAX_FRAME_BYTES = 8 * 1024

private const val ALAC_MIN_BUFFER_BYTES = 16 * 1024

/** RFC 6716 规定的 Opus 单包最大字节数 */
private const val OPUS_MAX_PACKET_BYTES = 1275

private const val VORBIS_MAX_PACKET_BYTES = 64 * 1024

private const val AMR_NB_MAX_FRAME_BYTES = 32
private const val AMR_WB_MAX_FRAME_BYTES = 61

/** FLAC 单帧字节数上限：优先用 STREAMINFO 给出的最大帧长，未知时按整块原始样本估算 */
private fun flacFrameCapacity(format: FlacStreamFormat): Int {
    if (format.maxFrameSize > 0) return format.maxFrameSize.coerceAtLeast(MIN_FLAC_BUFFER_BYTES)
    val bytesPerSample = (format.bitsPerSample + BITS_PER_BYTE - 1) / BITS_PER_BYTE
    val estimated = format.maxBlockSize.toLong() * format.channelCount * bytesPerSample + FLAC_FRAME_OVERHEAD
    return estimated.coerceIn(MIN_FLAC_BUFFER_BYTES.toLong(), MAX_FLAC_BUFFER_BYTES.toLong()).toInt()
}

private const val MIN_FLAC_BUFFER_BYTES = 8 * 1024
private const val MAX_FLAC_BUFFER_BYTES = 4 * 1024 * 1024
private const val FLAC_FRAME_OVERHEAD = 64

@OptIn(UnstableApi::class)
private fun pcmEncodingOf(sampleFormat: PcmSampleFormat): Int = when (sampleFormat) {
    PcmSampleFormat.Unsigned8 -> C.ENCODING_PCM_8BIT
    PcmSampleFormat.Signed16 -> C.ENCODING_PCM_16BIT
    PcmSampleFormat.Signed24 -> C.ENCODING_PCM_24BIT
    PcmSampleFormat.Signed32 -> C.ENCODING_PCM_32BIT
    PcmSampleFormat.Float32 -> C.ENCODING_PCM_FLOAT
    PcmSampleFormat.Float64 -> C.ENCODING_PCM_DOUBLE
}

@OptIn(UnstableApi::class)
private fun flacPcmEncodingOf(bitsPerSample: Int): Int = when (bitsPerSample) {
    8 -> C.ENCODING_PCM_8BIT
    16 -> C.ENCODING_PCM_16BIT
    24 -> C.ENCODING_PCM_24BIT
    32 -> C.ENCODING_PCM_32BIT
    else -> C.ENCODING_INVALID
}

private fun mp3MimeTypeOf(layer: MpegLayer): String = when (layer) {
    MpegLayer.Layer1 -> MimeTypes.AUDIO_MPEG_L1
    MpegLayer.Layer2 -> MimeTypes.AUDIO_MPEG_L2
    MpegLayer.Layer3 -> MimeTypes.AUDIO_MPEG
}

/** fLaC 标记 + 置末块标志的 STREAMINFO 块头 + 34 字节 STREAMINFO（MD5 留空） */
private fun flacMarkerAndStreamInfo(format: FlacStreamFormat): ByteArray {
    val block = ByteArray(FLAC_CSD_BYTES)
    "fLaC".toByteArray(Charsets.US_ASCII).copyInto(block, 0)
    block[4] = 0x80.toByte()
    block[7] = 34
    putUnsignedBigEndian(block, 8, format.minBlockSize.toLong(), 2)
    putUnsignedBigEndian(block, 10, format.maxBlockSize.toLong(), 2)
    putUnsignedBigEndian(block, 12, format.minFrameSize.toLong(), 3)
    putUnsignedBigEndian(block, 15, format.maxFrameSize.toLong(), 3)
    val packed = ((format.sampleRate.toLong() and 0xFFFFF) shl 44) or
        (((format.channelCount - 1).toLong() and 0x7) shl 41) or
        (((format.bitsPerSample - 1).toLong() and 0x1F) shl 36) or
        (format.totalSamples and 0xFFFFFFFFFL)
    putUnsignedBigEndian(block, 18, packed, 8)
    return block
}

private const val FLAC_CSD_BYTES = 42

/** 24 字节 ALACSpecificConfig magic cookie，字段按大端序号排列 */
private fun alacMagicCookie(format: AlacStreamFormat): ByteArray {
    val cookie = ByteArray(ALAC_COOKIE_BYTES)
    putUnsignedBigEndian(cookie, 0, format.frameLength.toLong(), 4)
    cookie[4] = 0
    cookie[5] = format.bitDepth.toByte()
    cookie[6] = format.pb.toByte()
    cookie[7] = format.mb.toByte()
    cookie[8] = format.kb.toByte()
    cookie[9] = format.channelCount.toByte()
    putUnsignedBigEndian(cookie, 10, ALAC_MAX_RUN, 2)
    putUnsignedBigEndian(cookie, 12, format.maxFrameBytes.toLong(), 4)
    putUnsignedBigEndian(cookie, 16, ALAC_AVERAGE_BITRATE, 4)
    putUnsignedBigEndian(cookie, 20, format.sampleRate.toLong(), 4)
    return cookie
}

private const val ALAC_COOKIE_BYTES = 24
private const val ALAC_MAX_RUN = 255L
private const val ALAC_AVERAGE_BITRATE = 0L

private fun putUnsignedBigEndian(target: ByteArray, offset: Int, value: Long, byteCount: Int) {
    for (index in 0 until byteCount) {
        val shift = (byteCount - 1 - index) * BITS_PER_BYTE
        target[offset + index] = ((value ushr shift) and 0xFF).toByte()
    }
}