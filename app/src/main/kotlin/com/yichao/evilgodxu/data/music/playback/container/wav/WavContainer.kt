package com.yichao.evilgodxu.data.music.playback.container.wav

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.ContainerBytes
import com.yichao.evilgodxu.data.music.playback.container.ContainerOpener
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.FrameLinearSeekIndex
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.pcm.PcmDemuxer
import com.yichao.evilgodxu.data.music.playback.container.readBytes

/**
 * RIFF/WAVE 容器探测与打开。
 *
 * 只接管未压缩 PCM 与 IEEE 浮点；A-law/µ-law/ADPCM 等压缩变体返回 null 交给后续实现，
 * 与提取器链的嗅探语义一致。已确认 RIFF/WAVE 身份后的结构损坏直接报错。
 */
internal object WavContainer : ContainerOpener {

    override fun open(source: RandomAccessSource): AudioDemuxer? {
        if (source.size < RIFF_HEADER_BYTES) return null
        val riff = source.readBytes(0, RIFF_HEADER_BYTES)
        if (!ContainerBytes.matches(riff, 0, RIFF_TAG) ||
            !ContainerBytes.matches(riff, 8, WAVE_TAG)
        ) {
            return null
        }
        var format: PcmStreamFormat? = null
        var position = RIFF_HEADER_BYTES.toLong()
        while (position < source.size) {
            if (source.size - position < CHUNK_HEADER_BYTES) {
                throw DemuxException.MalformedContainer("块头越过容器末尾：偏移 $position")
            }
            val header = source.readBytes(position, CHUNK_HEADER_BYTES)
            val id = ContainerBytes.ascii(header, 0, CHUNK_ID_BYTES)
            val size = ContainerBytes.u32le(header, CHUNK_SIZE_OFFSET)
            val bodyStart = position + CHUNK_HEADER_BYTES
            when (id) {
                FMT_ID -> {
                    if (size < MIN_FMT_BYTES) {
                        throw DemuxException.MalformedContainer("fmt 块长度不足：$size")
                    }
                    val paddedSize = size + (size and 1L)
                    if (paddedSize > source.size - bodyStart) {
                        throw DemuxException.MalformedContainer("fmt 块越过容器末尾")
                    }
                    val length = minOf(size, MAX_FMT_BYTES).toInt()
                    val fields = source.readBytes(bodyStart, length)
                    format = parseFormat(fields) ?: return null
                    position = bodyStart + paddedSize
                }

                DATA_ID -> {
                    val pcm = format
                        ?: throw DemuxException.MalformedContainer("data 块出现在 fmt 之前")
                    val available = source.size - bodyStart
                    val rawDataBytes = if (size in 1 until available) size else available
                    val frameSize = pcm.frameSize
                    // 末尾不足一帧的零头不进媒体时长，也不交付
                    val dataBytes = rawDataBytes / frameSize * frameSize
                    val frameCount = dataBytes / frameSize
                    val info = AudioStreamInfo(
                        format = pcm,
                        dataStartOffset = bodyStart,
                        dataLengthBytes = dataBytes,
                        durationUs = AudioTime.samplesToDurationUs(frameCount, pcm.sampleRate),
                    )
                    val seekIndex = FrameLinearSeekIndex(
                        dataStartOffset = bodyStart,
                        frameSize = frameSize,
                        sampleRate = pcm.sampleRate,
                        frameCount = frameCount,
                    )
                    return PcmDemuxer(source, info, pcm, seekIndex)
                }

                else -> {
                    val paddedSize = size + (size and 1L)
                    if (paddedSize > source.size - bodyStart) {
                        throw DemuxException.MalformedContainer("块 $id 越过容器末尾")
                    }
                    position = bodyStart + paddedSize
                }
            }
        }
        throw DemuxException.MalformedContainer("未找到 data 块")
    }

    private fun parseFormat(fields: ByteArray): PcmStreamFormat? {
        val tag = ContainerBytes.u16le(fields, FORMAT_TAG_OFFSET)
        val subFormat = if (tag == WAVE_FORMAT_EXTENSIBLE && fields.size >= EXTENSIBLE_SUBFORMAT_END) {
            ContainerBytes.u16le(fields, EXTENSIBLE_SUBFORMAT_OFFSET)
        } else {
            tag
        }
        val channelCount = ContainerBytes.u16le(fields, CHANNEL_COUNT_OFFSET)
        val sampleRateLong = ContainerBytes.u32le(fields, SAMPLE_RATE_OFFSET)
        val bitsPerSample = ContainerBytes.u16le(fields, BITS_PER_SAMPLE_OFFSET)
        if (channelCount !in 1..MAX_CHANNELS) {
            throw DemuxException.MalformedContainer("声道数非法：$channelCount")
        }
        if (sampleRateLong !in 1..MAX_SAMPLE_RATE) {
            throw DemuxException.MalformedContainer("采样率非法：$sampleRateLong")
        }
        val sampleFormat = pcmSampleFormatOf(subFormat, bitsPerSample) ?: return null
        return PcmStreamFormat(
            sampleFormat = sampleFormat,
            sampleRate = sampleRateLong.toInt(),
            channelCount = channelCount,
        )
    }

    private fun pcmSampleFormatOf(tag: Int, bitsPerSample: Int): PcmSampleFormat? = when (tag) {
        WAVE_FORMAT_PCM -> when (bitsPerSample) {
            8 -> PcmSampleFormat.Unsigned8
            16 -> PcmSampleFormat.Signed16
            24 -> PcmSampleFormat.Signed24
            32 -> PcmSampleFormat.Signed32
            else -> null
        }

        WAVE_FORMAT_IEEE_FLOAT -> when (bitsPerSample) {
            32 -> PcmSampleFormat.Float32
            64 -> PcmSampleFormat.Float64
            else -> null
        }

        else -> null
    }

    private const val RIFF_HEADER_BYTES = 12
    private const val CHUNK_HEADER_BYTES = 8
    private const val CHUNK_ID_BYTES = 4
    private const val RIFF_TAG = "RIFF"
    private const val WAVE_TAG = "WAVE"
    private const val FMT_ID = "fmt "
    private const val DATA_ID = "data"

    /** fmt 基础段至少到 bitsPerSample 字段结束 */
    private const val MIN_FMT_BYTES = 16L

    /** WAVEFORMATEXTENSIBLE 定长 40 字节 */
    private const val MAX_FMT_BYTES = 40L
    private const val FORMAT_TAG_OFFSET = 0
    private const val CHANNEL_COUNT_OFFSET = 2
    private const val SAMPLE_RATE_OFFSET = 4
    private const val BITS_PER_SAMPLE_OFFSET = 14
    private const val EXTENSIBLE_SUBFORMAT_OFFSET = 24
    private const val EXTENSIBLE_SUBFORMAT_END = 26
    private const val CHUNK_SIZE_OFFSET = 4
    private const val MAX_CHANNELS = 64
    private const val MAX_SAMPLE_RATE = 768_000L
    private const val WAVE_FORMAT_PCM = 0x0001
    private const val WAVE_FORMAT_IEEE_FLOAT = 0x0003
    private const val WAVE_FORMAT_EXTENSIBLE = 0xFFFE
}
