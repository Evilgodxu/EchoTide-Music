package com.yichao.evilgodxu.data.music.playback.container

/**
 * 单包缓冲容量：必须容纳解复用器可能交付的最大一包（一帧）。
 * 与各容器规格的帧长上限对应；未知上限按常见帧长预留。
 */
internal fun packetCapacityOf(format: AudioStreamFormat): Int = when (format) {
    is PcmStreamFormat -> PCM_CHUNK_BYTES
    is AiffCompressedStreamFormat -> when (format.compression) {
        AiffCompression.Ima4 -> format.compression.encodedBytesPerUnit(format.channelCount)
        AiffCompression.Ulaw, AiffCompression.Alaw -> PCM_CHUNK_BYTES
    }
    is FlacStreamFormat -> flacFrameCapacity(format)
    is Mp3StreamFormat -> MP3_PACKET_BYTES
    is AacStreamFormat -> ADTS_MAX_FRAME_BYTES
    is AlacStreamFormat -> format.maxFrameBytes.coerceAtLeast(ALAC_MIN_BUFFER_BYTES)
    is OpusStreamFormat -> OPUS_MAX_PACKET_BYTES
    is VorbisStreamFormat -> VORBIS_MAX_PACKET_BYTES
    is AmrStreamFormat -> AMR_WB_MAX_FRAME_BYTES
    is ApeStreamFormat -> format.maxFrameBytes + APE_PACKET_OVERHEAD_BYTES
}

/** PCM 每包切块上限，与既有 WAV 提取器保持一致 */
private const val PCM_CHUNK_BYTES = 64 * 1024

private const val MP3_PACKET_BYTES = 8 * 1024

/** ADTS 帧长字段为 13 位（上限 8191 字节），按 8 KiB 预留 */
private const val ADTS_MAX_FRAME_BYTES = 8 * 1024

private const val ALAC_MIN_BUFFER_BYTES = 16 * 1024

/** RFC 6716 规定的 Opus 单包最大字节数 */
internal const val OPUS_MAX_PACKET_BYTES = 1275

private const val VORBIS_MAX_PACKET_BYTES = 64 * 1024

internal const val AMR_NB_MAX_FRAME_BYTES = 32
internal const val AMR_WB_MAX_FRAME_BYTES = 61

// 1 字节对齐前缀 + 帧头（4 字节帧长）+ 4 字节解码预读余量
private const val APE_PACKET_OVERHEAD_BYTES = 12

private const val BITS_PER_BYTE = 8
private const val MIN_FLAC_BUFFER_BYTES = 8 * 1024
private const val MAX_FLAC_BUFFER_BYTES = 4 * 1024 * 1024
private const val FLAC_FRAME_OVERHEAD = 64

/** FLAC 单帧字节数上限：优先用 STREAMINFO 给出的最大帧长，未知时按整块原始样本估算 */
private fun flacFrameCapacity(format: FlacStreamFormat): Int {
    if (format.maxFrameSize > 0) return format.maxFrameSize.coerceAtLeast(MIN_FLAC_BUFFER_BYTES)
    val bytesPerSample = (format.bitsPerSample + BITS_PER_BYTE - 1) / BITS_PER_BYTE
    val estimated = format.maxBlockSize.toLong() * format.channelCount * bytesPerSample + FLAC_FRAME_OVERHEAD
    return estimated.coerceIn(MIN_FLAC_BUFFER_BYTES.toLong(), MAX_FLAC_BUFFER_BYTES.toLong()).toInt()
}