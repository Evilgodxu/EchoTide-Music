package com.yichao.evilgodxu.data.music.playback.wav

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import com.yichao.evilgodxu.data.music.playback.PcmConversion
import com.yichao.evilgodxu.data.music.playback.pcm.ContainerBytes
import com.yichao.evilgodxu.data.music.playback.pcm.PcmAudioStream
import com.yichao.evilgodxu.data.music.playback.pcm.PeekCursor
import kotlin.math.min

/**
 * WAV（RIFF/WAVE）解析：识别块结构后把 PCM 原样交给输出层，样本一个字节都不改。
 *
 * 只接管未压缩的 PCM 与 IEEE 浮点；A-law / µ-law / ADPCM 等压缩变体嗅探即失败，
 * 由提取器列表里后续的实现处理，避免把不认识的载荷当线性 PCM 播出去。
 */
@OptIn(UnstableApi::class)
internal class WavExtractor : Extractor {

    private var output: ExtractorOutput? = null
    private var stream: PcmAudioStream? = null
    private var pendingSeekTimeUs = C.TIME_UNSET

    override fun sniff(input: ExtractorInput): Boolean {
        val header = runCatching { parseHeader(input) }.getOrNull()
        input.resetPeekPosition()
        return header != null
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        stream = null
        pendingSeekTimeUs = C.TIME_UNSET
    }

    override fun seek(position: Long, timeUs: Long) {
        val current = stream
        if (current == null) pendingSeekTimeUs = timeUs else current.seek(timeUs)
    }

    override fun read(input: ExtractorInput, positionHolder: PositionHolder): Int {
        var current = stream
        if (current == null) {
            val header = parseHeader(input) ?: return Extractor.RESULT_CONTINUE
            skipTo(input, header.dataStartPosition)
            current = PcmAudioStream(
                output = checkNotNull(output) { "read 前必须先 init" },
                format = header.format,
                sampleRate = header.sampleRate,
                frameSize = header.frameSize,
                dataStartPosition = header.dataStartPosition,
                dataSizeBytes = header.dataSizeBytes,
            ).also { stream = it }
            if (pendingSeekTimeUs != C.TIME_UNSET) {
                current.seek(pendingSeekTimeUs)
                pendingSeekTimeUs = C.TIME_UNSET
            }
        }
        return current.read(input, positionHolder)
    }

    override fun release() {
        output = null
        stream = null
        pendingSeekTimeUs = C.TIME_UNSET
    }

    private fun parseHeader(input: ExtractorInput): WavHeader? {
        val cursor = PeekCursor(input)
        val riff = cursor.readBytes(RIFF_HEADER_BYTES) ?: return null
        if (!ContainerBytes.matches(riff, 0, "RIFF") || !ContainerBytes.matches(riff, 8, "WAVE")) {
            throw ParserException.createForMalformedContainer("不是 RIFF/WAVE 容器", null)
        }
        var pcm: PcmFormat? = null
        while (true) {
            val chunk = cursor.readBytes(CHUNK_HEADER_BYTES) ?: return null
            val size = ContainerBytes.u32le(chunk, 4)
            when (ContainerBytes.ascii(chunk, 0, 4)) {
                "fmt " -> {
                    pcm = readFormatChunk(cursor, size) ?: return null
                }

                "data" -> {
                    val format = pcm
                        ?: throw ParserException.createForMalformedContainer("data 块出现在 fmt 之前", null)
                    return format.headerOf(cursor.position, dataSizeOf(cursor, size))
                }

                else -> if (!cursor.skip(chunkBytes(size))) return null
            }
        }
    }

    /** 读 fmt 块；EXTENSIBLE 的版本另带有效位深、声道掩码与子格式 */
    private fun readFormatChunk(cursor: PeekCursor, size: Long): PcmFormat? {
        if (size < MIN_FMT_BYTES) {
            throw ParserException.createForMalformedContainer("fmt 块长度不足：$size", null)
        }
        val length = min(size, MAX_FMT_BYTES.toLong()).toInt()
        val fields = cursor.readBytes(length) ?: return null
        if (!cursor.skip(size - length + (size and 1))) return null
        val tag = ContainerBytes.u16le(fields, 0)
        val subFormat = if (tag == WAVE_FORMAT_EXTENSIBLE && fields.size >= EXTENSIBLE_SUBFORMAT_OFFSET_END) {
            ContainerBytes.u16le(fields, EXTENSIBLE_SUBFORMAT_OFFSET)
        } else {
            tag
        }
        val pcmEncoding = pcmEncodingOf(subFormat, ContainerBytes.u16le(fields, BITS_PER_SAMPLE_OFFSET))
            ?: throw ParserException.createForUnsupportedContainerFeature(
                "不支持的 WAV 编码：格式 $subFormat，${ContainerBytes.u16le(fields, BITS_PER_SAMPLE_OFFSET)} 位",
            )
        val channelCount = ContainerBytes.u16le(fields, CHANNEL_COUNT_OFFSET)
        val sampleRate = ContainerBytes.u32le(fields, SAMPLE_RATE_OFFSET)
        if (channelCount !in 1..MAX_CHANNELS) {
            throw ParserException.createForMalformedContainer("声道数非法：$channelCount", null)
        }
        if (sampleRate !in 1..MAX_SAMPLE_RATE.toLong()) {
            throw ParserException.createForMalformedContainer("采样率非法：$sampleRate", null)
        }
        return PcmFormat(
            pcmEncoding = pcmEncoding,
            channelCount = channelCount,
            sampleRate = sampleRate.toInt(),
            frameSize = PcmConversion.byteDepth(pcmEncoding) * channelCount,
        )
    }

    /** data 块长度为 0 或超出文件时按实际剩余字节计 */
    private fun dataSizeOf(cursor: PeekCursor, declared: Long): Long {
        val available = cursor.remainingBytes()
        return if (declared in 1 until available) declared else available
    }

    private fun skipTo(input: ExtractorInput, target: Long) {
        var remaining = target - input.position
        while (remaining > 0) {
            val step = min(remaining, Int.MAX_VALUE.toLong()).toInt()
            input.skipFully(step)
            remaining -= step
        }
    }

    private fun chunkBytes(size: Long): Long = size + (size and 1)

    private fun pcmEncodingOf(tag: Int, bitsPerSample: Int): Int? = when (tag) {
        WAVE_FORMAT_PCM -> when (bitsPerSample) {
            8 -> C.ENCODING_PCM_8BIT
            16 -> C.ENCODING_PCM_16BIT
            24 -> C.ENCODING_PCM_24BIT
            32 -> C.ENCODING_PCM_32BIT
            else -> null
        }

        WAVE_FORMAT_IEEE_FLOAT -> when (bitsPerSample) {
            32 -> C.ENCODING_PCM_FLOAT
            64 -> C.ENCODING_PCM_DOUBLE
            else -> null
        }

        else -> null
    }

    private data class PcmFormat(
        val pcmEncoding: Int,
        val channelCount: Int,
        val sampleRate: Int,
        val frameSize: Int,
    ) {
        fun headerOf(dataStartPosition: Long, dataSizeBytes: Long): WavHeader = WavHeader(
            format = Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(pcmEncoding)
                .setChannelCount(channelCount)
                .setSampleRate(sampleRate)
                .setMaxInputSize(MAX_SAMPLE_BYTES)
                .setAverageBitrate(sampleRate * frameSize * 8)
                .build(),
            sampleRate = sampleRate,
            frameSize = frameSize,
            dataStartPosition = dataStartPosition,
            dataSizeBytes = dataSizeBytes,
        )
    }

    private class WavHeader(
        val format: Format,
        val sampleRate: Int,
        val frameSize: Int,
        val dataStartPosition: Long,
        val dataSizeBytes: Long,
    )

    private companion object {
        const val RIFF_HEADER_BYTES = 12
        const val CHUNK_HEADER_BYTES = 8
        const val MIN_FMT_BYTES = 16

        /** WAVEFORMATEXTENSIBLE 定长 40，含子格式 GUID 首两字节 */
        const val MAX_FMT_BYTES = 40
        const val EXTENSIBLE_SUBFORMAT_OFFSET = 24
        const val EXTENSIBLE_SUBFORMAT_OFFSET_END = 26
        const val CHANNEL_COUNT_OFFSET = 2
        const val SAMPLE_RATE_OFFSET = 4
        const val BITS_PER_SAMPLE_OFFSET = 14
        const val MAX_CHANNELS = 64
        const val MAX_SAMPLE_RATE = 768_000
        const val MAX_SAMPLE_BYTES = 64 * 1024
        const val WAVE_FORMAT_PCM = 0x0001
        const val WAVE_FORMAT_IEEE_FLOAT = 0x0003
        const val WAVE_FORMAT_EXTENSIBLE = 0xFFFE
    }
}
