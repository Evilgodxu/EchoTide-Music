package com.yichao.evilgodxu.data.music.playback.container.ogg

import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.OpusStreamFormat

/** OpusHead、OpusTags 识别与 Opus 包时长解析 */
internal object OggOpus {

    const val SAMPLE_RATE = 48_000

    private const val HEAD_FIXED_BYTES = 19
    private const val HEAD_MAPPING_FIXED_BYTES = 21

    fun isOpusHead(bytes: ByteArray, length: Int): Boolean = matches(bytes, length, "OpusHead")

    fun isHeaderPacket(bytes: ByteArray, length: Int): Boolean =
        isOpusHead(bytes, length) || matches(bytes, length, "OpusTags")

    fun parseHead(bytes: ByteArray, length: Int): OpusStreamFormat {
        if (length < HEAD_FIXED_BYTES) {
            throw DemuxException.MalformedContainer("OpusHead 长度不足：$length")
        }
        val version = bytes[8].toInt() and 0xFF
        if ((version and 0xF0) != 0) {
            throw DemuxException.MalformedContainer("OpusHead 版本不受支持：$version")
        }
        val channelCount = bytes[9].toInt() and 0xFF
        if (channelCount == 0) {
            throw DemuxException.MalformedContainer("OpusHead 声道数为 0")
        }
        val preSkip = (bytes[10].toInt() and 0xFF) or ((bytes[11].toInt() and 0xFF) shl 8)
        val inputSampleRate = readUInt32Le(bytes, 12)
        val outputGain = ((bytes[16].toInt() and 0xFF) or
            ((bytes[17].toInt() and 0xFF) shl 8)).toShort().toInt()
        val mappingFamily = bytes[18].toInt() and 0xFF
        if (mappingFamily == 0) {
            if (channelCount > 2) {
                throw DemuxException.MalformedContainer("OpusHead 映射族 0 声道数非法：$channelCount")
            }
            return OpusStreamFormat(
                sampleRate = SAMPLE_RATE,
                channelCount = channelCount,
                preSkipSamples = preSkip,
                inputSampleRate = inputSampleRate,
                outputGainQ8 = outputGain,
                mappingFamily = 0,
                streamCount = 1,
                coupledCount = channelCount - 1,
            )
        }
        if (length < HEAD_MAPPING_FIXED_BYTES + channelCount) {
            throw DemuxException.MalformedContainer("OpusHead 声道映射表不完整")
        }
        val streamCount = bytes[19].toInt() and 0xFF
        val coupledCount = bytes[20].toInt() and 0xFF
        val totalStreams = streamCount + coupledCount
        if (streamCount == 0 || coupledCount > streamCount || totalStreams > 255) {
            throw DemuxException.MalformedContainer(
                "OpusHead 流配置非法：streams=$streamCount coupled=$coupledCount",
            )
        }
        if (channelCount > totalStreams) {
            throw DemuxException.MalformedContainer(
                "OpusHead 声道数 $channelCount 超过可映射声道数 $totalStreams",
            )
        }
        val channelMapping = List(channelCount) { index ->
            bytes[HEAD_MAPPING_FIXED_BYTES + index].toInt() and 0xFF
        }
        return OpusStreamFormat(
            sampleRate = SAMPLE_RATE,
            channelCount = channelCount,
            preSkipSamples = preSkip,
            inputSampleRate = inputSampleRate,
            outputGainQ8 = outputGain,
            mappingFamily = mappingFamily,
            streamCount = streamCount,
            coupledCount = coupledCount,
            channelMapping = channelMapping,
        )
    }

    /** 由 TOC 计算包内全部帧的总样本数（48 kHz 口径） */
    fun packetSamples(bytes: ByteArray, length: Int): Long {
        if (length <= 0) return 0L
        val toc = bytes[0].toInt() and 0xFF
        val code = toc and 0x03
        val frames: Long = when (code) {
            0 -> 1L
            1, 2 -> 2L
            else -> if (length > 1) (bytes[1].toInt() and 0x3F).toLong() else 0L
        }
        val config = toc ushr 3
        val frameSamples: Long = when {
            config >= 16 -> 120L shl (config and 0x03)
            config >= 12 -> 480L shl (config and 0x01)
            (config and 0x03) == 3 -> 2_880L
            else -> 480L shl (config and 0x03)
        }
        return frames * frameSamples
    }

    private fun matches(bytes: ByteArray, length: Int, text: String): Boolean {
        if (length < text.length) return false
        for (index in text.indices) {
            if (bytes[index] != text[index].code.toByte()) return false
        }
        return true
    }

    private fun readUInt32Le(bytes: ByteArray, at: Int): Long =
        (bytes[at].toLong() and 0xFF) or
            ((bytes[at + 1].toLong() and 0xFF) shl 8) or
            ((bytes[at + 2].toLong() and 0xFF) shl 16) or
            ((bytes[at + 3].toLong() and 0xFF) shl 24)
}
