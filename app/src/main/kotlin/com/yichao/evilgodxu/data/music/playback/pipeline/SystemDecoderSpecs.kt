package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.audio.bitDepth
import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AmrStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.OpusStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.VorbisStreamFormat

/**
 * 系统解码器（MediaCodec）的规格：从容器规格映射出 MIME、基础参数与 csd-0/csd-1。
 * 只描述建解码器所需的纯数据，不触碰 Android API，便于脱离设备校验映射。
 */
internal data class SystemDecoderSpec(
    val mime: String,
    val sampleRate: Int,
    val channelCount: Int,
    val codecSpecificData: List<ByteArray> = emptyList(),
)

/**
 * 容器规格到系统解码器规格的映射；全部有损/无损压缩格式都给出平台路径，
 * 线性 PCM 由进程内直通解码，不经过 MediaCodec。
 */
internal fun systemDecoderSpecFor(format: AudioStreamFormat): SystemDecoderSpec? = when (format) {
    is FlacStreamFormat -> SystemDecoderSpec(
        mime = MIME_FLAC,
        sampleRate = format.sampleRate,
        channelCount = format.channelCount,
        codecSpecificData = listOf(flacStreamHeader(format)),
    )

    is AacStreamFormat -> SystemDecoderSpec(
        mime = MIME_AAC,
        sampleRate = format.sampleRate,
        channelCount = format.channelCount,
        codecSpecificData = listOf(format.audioSpecificConfig),
    )

    is Mp3StreamFormat -> SystemDecoderSpec(
        mime = MIME_MPEG,
        sampleRate = format.sampleRate,
        channelCount = format.channelCount,
    )

    is OpusStreamFormat -> SystemDecoderSpec(
        mime = MIME_OPUS,
        sampleRate = OPUS_DECODE_SAMPLE_RATE,
        channelCount = format.channelCount,
        // 平台 Opus 解码器除 OpusHead 外还要求 csd-1（起播前预跳样本换算成纳秒）
        // 与 csd-2（寻址预滚 80ms）；缺了这两块解码器会吞掉输入却不吐输出。
        codecSpecificData = listOf(
            format.toOpusHead(),
            littleEndianLong(format.preSkipSamples * NANOS_PER_SECOND / OPUS_DECODE_SAMPLE_RATE),
            littleEndianLong(OPUS_SEEK_PREROLL_NANOS),
        ),
    )

    is AlacStreamFormat -> SystemDecoderSpec(
        mime = MIME_ALAC,
        sampleRate = format.sampleRate,
        channelCount = format.channelCount,
        codecSpecificData = listOf(alacMagicCookie(format)),
    )

    is VorbisStreamFormat -> SystemDecoderSpec(
        mime = MIME_VORBIS,
        sampleRate = format.sampleRate,
        channelCount = format.channelCount,
        // 与 Media3 Vorbis 解码器一致：ident 放 csd-0，setup 放 csd-1（comment 头不进解码器）
        codecSpecificData = listOf(format.identificationHeader, format.setupHeader),
    )

    is AmrStreamFormat -> SystemDecoderSpec(
        mime = if (format.wideBand) MIME_AMR_WB else MIME_AMR_NB,
        sampleRate = format.sampleRate,
        channelCount = format.channelCount,
    )

    else -> null
}

/**
 * MediaCodec FLAC 解码器要求的 csd-0：4 字节 "fLaC" + 4 字节 STREAMINFO 块头 + 34 字节块体。
 * 与 FLAC 文件里流头的前 42 字节一致（MD5 留空）。
 */
internal fun flacStreamHeader(format: FlacStreamFormat): ByteArray {
    val header = ByteArray(FLAC_STREAM_HEADER_BYTES)
    "fLaC".toByteArray(Charsets.US_ASCII).copyInto(header, 0)
    header[4] = 0x80.toByte() // 最后一个元数据块
    header[5] = 0 // STREAMINFO 类型 0
    header[6] = 0
    header[7] = STREAMINFO_BYTES.toByte()
    writeU16Be(header, 8, format.minBlockSize)
    writeU16Be(header, 10, format.maxBlockSize)
    writeU24Be(header, 12, format.minFrameSize)
    writeU24Be(header, 15, format.maxFrameSize)
    val packed = (format.sampleRate.toLong() and 0xFFFFF) shl 44 or
        ((format.channelCount - 1).toLong() and 0x7) shl 41 or
        ((format.bitsPerSample - 1).toLong() and 0x1F) shl 36 or
        (format.totalSamples and 0xFFFFFFFFFL)
    for (index in 0 until 8) {
        header[18 + index] = (packed ushr (56 - index * 8)).toByte()
    }
    return header
}

/** MediaCodec ALAC 解码器要求的 csd-0：24 字节 ALACSpecificConfig magic cookie */
internal fun alacMagicCookie(format: AlacStreamFormat): ByteArray {
    val cookie = ByteArray(ALAC_COOKIE_BYTES)
    writeU32Be(cookie, 0, format.frameLength)
    cookie[4] = 0 // compatibleVersion
    cookie[5] = format.bitDepth.toByte()
    cookie[6] = format.pb.toByte()
    cookie[7] = format.mb.toByte()
    cookie[8] = format.kb.toByte()
    cookie[9] = format.channelCount.toByte()
    writeU16Be(cookie, 10, ALAC_MAX_RUN)
    writeU32Be(cookie, 12, format.maxFrameBytes)
    writeU32Be(cookie, 16, 0) // avgBitRate
    writeU32Be(cookie, 20, format.sampleRate)
    return cookie
}

private fun writeU16Be(target: ByteArray, offset: Int, value: Int) {
    target[offset] = (value ushr 8).toByte()
    target[offset + 1] = value.toByte()
}

private fun writeU24Be(target: ByteArray, offset: Int, value: Int) {
    target[offset] = (value ushr 16).toByte()
    target[offset + 1] = (value ushr 8).toByte()
    target[offset + 2] = value.toByte()
}

private fun writeU32Be(target: ByteArray, offset: Int, value: Int) {
    target[offset] = (value ushr 24).toByte()
    target[offset + 1] = (value ushr 16).toByte()
    target[offset + 2] = (value ushr 8).toByte()
    target[offset + 3] = value.toByte()
}

private fun littleEndianLong(value: Long): ByteArray =
    ByteArray(8) { index -> (value ushr (index * 8)).toByte() }

internal const val MIME_FLAC = "audio/flac"
internal const val MIME_AAC = "audio/mp4a-latm"
internal const val MIME_MPEG = "audio/mpeg"
internal const val MIME_OPUS = "audio/opus"
internal const val MIME_ALAC = "audio/alac"
internal const val MIME_VORBIS = "audio/vorbis"
internal const val MIME_AMR_NB = "audio/3gpp"
internal const val MIME_AMR_WB = "audio/amr-wb"

private const val OPUS_DECODE_SAMPLE_RATE = 48_000
private const val NANOS_PER_SECOND = 1_000_000_000L
private const val OPUS_SEEK_PREROLL_NANOS = 80_000_000L
private const val FLAC_STREAM_HEADER_BYTES = 42
private const val STREAMINFO_BYTES = 34
private const val ALAC_COOKIE_BYTES = 24
private const val ALAC_MAX_RUN = 255