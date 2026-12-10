package com.yichao.evilgodxu.data.music.playback.aiff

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
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * AIFF / AIFC 解析：与 WAV 同为定长帧的 PCM 容器，差别只在块头与样本字节序。
 *
 * 样本按声明的大端或小端原样交出，字节序交给 PCM 编码表达，转换由输出层统一做。
 * 压缩类型不在支持范围（A-law / µ-law / IMA4 / MACE 等）时嗅探即失败，
 * 不接管也就不会把压缩载荷当线性 PCM 播出。
 */
@OptIn(UnstableApi::class)
internal class AiffExtractor : Extractor {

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

    /**
     * 逐块扫描到 SSND。COMM 须在前（编码器的一致写法）：SSND 之后就是成兆的样本，
     * 为找 COMM 而跨过整段音频不划算，这种排布直接判容器不成立。
     */
    private fun parseHeader(input: ExtractorInput): AiffHeader? {
        val cursor = PeekCursor(input)
        val form = cursor.readBytes(FORM_HEADER_BYTES) ?: return null
        if (!ContainerBytes.matches(form, 0, "FORM")) {
            throw ParserException.createForMalformedContainer("不是 FORM 容器", null)
        }
        val isAifc = ContainerBytes.matches(form, 8, "AIFC")
        if (!isAifc && !ContainerBytes.matches(form, 8, "AIFF")) {
            throw ParserException.createForMalformedContainer("既不是 AIFF 也不是 AIFC", null)
        }
        var common: CommonChunk? = null
        while (true) {
            val chunk = cursor.readBytes(CHUNK_HEADER_BYTES) ?: return null
            val size = ContainerBytes.u32be(chunk, 4)
            when (ContainerBytes.ascii(chunk, 0, 4)) {
                "COMM" -> common = readCommonChunk(cursor, size, isAifc) ?: return null

                "SSND" -> {
                    val parsed = common
                        ?: throw ParserException.createForMalformedContainer("SSND 出现在 COMM 之前", null)
                    return readSoundData(cursor, size, parsed)
                }

                else -> if (!cursor.skip(chunkBytes(size))) return null
            }
        }
    }

    private fun readCommonChunk(cursor: PeekCursor, size: Long, isAifc: Boolean): CommonChunk? {
        if (size < COMM_MIN_BYTES) {
            throw ParserException.createForMalformedContainer("COMM 块长度不足：$size", null)
        }
        val length = min(size, COMM_MAX_BYTES.toLong()).toInt()
        val fields = cursor.readBytes(length) ?: return null
        if (!cursor.skip(size - length + (size and 1))) return null
        val channelCount = ContainerBytes.u16be(fields, 0)
        val frameCount = ContainerBytes.u32be(fields, 2)
        val sampleSize = ContainerBytes.u16be(fields, 6)
        val sampleRate = readExtendedFloat(fields, 8)
        val compression = if (isAifc && fields.size >= COMM_COMPRESSION_END) {
            ContainerBytes.ascii(fields, COMM_COMPRESSION_OFFSET, COMPRESSION_BYTES)
        } else {
            COMPRESSION_NONE
        }
        if (channelCount !in 1..MAX_CHANNELS) {
            throw ParserException.createForMalformedContainer("声道数非法：$channelCount", null)
        }
        if (!sampleRate.isFinite() || sampleRate !in 1.0..MAX_SAMPLE_RATE.toDouble()) {
            throw ParserException.createForMalformedContainer("采样率非法：$sampleRate", null)
        }
        val pcmEncoding = pcmEncodingOf(compression, sampleSize)
            ?: throw ParserException.createForUnsupportedContainerFeature("不支持的 AIFC 压缩类型：$compression")
        return CommonChunk(
            sampleRate = sampleRate.roundToInt(),
            frameSize = PcmConversion.byteDepth(pcmEncoding) * channelCount,
            frameCount = frameCount,
            format = Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(pcmEncoding)
                .setChannelCount(channelCount)
                .setSampleRate(sampleRate.roundToInt())
                .setMaxInputSize(MAX_SAMPLE_BYTES)
                .build(),
        )
    }

    /** SSND：偏移量与块大小之后才是样本，偏移量为对齐填充 */
    private fun readSoundData(cursor: PeekCursor, size: Long, common: CommonChunk): AiffHeader? {
        if (size < SSND_FIXED_BYTES) {
            throw ParserException.createForMalformedContainer("SSND 块长度不足：$size", null)
        }
        val fields = cursor.readBytes(SSND_FIXED_BYTES) ?: return null
        val offset = ContainerBytes.u32be(fields, 0)
        val dataStartPosition = cursor.position + offset
        val available = cursor.remainingBytes()
        // 帧数缺失时只信块长与实际剩余
        val declared = if (common.frameCount > 0) common.frameCount * common.frameSize else Long.MAX_VALUE
        val dataSizeBytes = listOf(declared, size - SSND_FIXED_BYTES - offset, available - offset)
            .min()
            .coerceAtLeast(0)
        return AiffHeader(
            format = common.format,
            sampleRate = common.sampleRate,
            frameSize = common.frameSize,
            dataStartPosition = dataStartPosition,
            dataSizeBytes = dataSizeBytes,
        )
    }

    /** 压缩类型到 PCM 编码；只认未压缩与整型/浮点直通 */
    private fun pcmEncodingOf(compression: String, sampleSize: Int): Int? = when (compression) {
        COMPRESSION_NONE, "twos" -> bigEndianEncodingOf(sampleSize)
        COMPRESSION_SOWT -> when (sampleSize) {
            16 -> C.ENCODING_PCM_16BIT
            24 -> C.ENCODING_PCM_24BIT
            32 -> C.ENCODING_PCM_32BIT
            else -> null
        }

        "raw " -> if (sampleSize == 8) C.ENCODING_PCM_8BIT else null
        "in24" -> C.ENCODING_PCM_24BIT_BIG_ENDIAN
        "in32" -> C.ENCODING_PCM_32BIT_BIG_ENDIAN
        "fl32", "FL32" -> C.ENCODING_PCM_FLOAT_BIG_ENDIAN
        "fl64", "FL64" -> C.ENCODING_PCM_DOUBLE_BIG_ENDIAN
        else -> null
    }

    /** 8 位 AIFF 是有符号的，Android 的 8 位 PCM 编码只表示无符号，故不接管 */
    private fun bigEndianEncodingOf(sampleSize: Int): Int? = when (sampleSize) {
        16 -> C.ENCODING_PCM_16BIT_BIG_ENDIAN
        24 -> C.ENCODING_PCM_24BIT_BIG_ENDIAN
        32 -> C.ENCODING_PCM_32BIT_BIG_ENDIAN
        else -> null
    }

    /** 80 位扩展浮点采样率：1 位符号 + 15 位指数 + 64 位尾数，偏置 16383 */
    private fun readExtendedFloat(bytes: ByteArray, at: Int): Double {
        val exponent = ((bytes[at].toInt() and 0x7F) shl 8) or (bytes[at + 1].toInt() and 0xFF)
        if (exponent == EXTENDED_MAX_EXPONENT) return Double.NaN
        var mantissa = 0.0
        for (i in 2 until EXTENDED_BYTES) {
            mantissa = mantissa * 256.0 + (bytes[at + i].toInt() and 0xFF)
        }
        val magnitude = mantissa * 2.0.pow(exponent - EXTENDED_BIAS - (EXTENDED_MANTISSA_BYTES * 8 - 1))
        return if (bytes[at].toInt() and 0x80 != 0) -magnitude else magnitude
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

    private data class CommonChunk(
        val sampleRate: Int,
        val frameSize: Int,
        val frameCount: Long,
        val format: Format,
    )

    private class AiffHeader(
        val format: Format,
        val sampleRate: Int,
        val frameSize: Int,
        val dataStartPosition: Long,
        val dataSizeBytes: Long,
    )

    private companion object {
        const val FORM_HEADER_BYTES = 12
        const val CHUNK_HEADER_BYTES = 8
        // 声道 2 + 帧数 4 + 位深 2 + 采样率 10
        const val COMM_MIN_BYTES = 18
        const val COMM_MAX_BYTES = 64
        const val COMM_COMPRESSION_OFFSET = 18
        const val COMM_COMPRESSION_END = 22
        const val COMPRESSION_BYTES = 4
        const val COMPRESSION_NONE = "NONE"
        const val COMPRESSION_SOWT = "sowt"
        // 偏移量 4 + 块大小 4
        const val SSND_FIXED_BYTES = 8
        const val EXTENDED_BYTES = 10
        const val EXTENDED_MANTISSA_BYTES = 8
        const val EXTENDED_BIAS = 16383
        const val EXTENDED_MAX_EXPONENT = 0x7FFF
        const val MAX_CHANNELS = 64
        const val MAX_SAMPLE_RATE = 768_000
        const val MAX_SAMPLE_BYTES = 64 * 1024
    }
}
