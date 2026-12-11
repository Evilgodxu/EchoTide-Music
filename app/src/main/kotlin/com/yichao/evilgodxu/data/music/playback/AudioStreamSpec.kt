package com.yichao.evilgodxu.data.music.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi

/** PCM 流的展示名，与容器格式名同处一行 */
internal const val PCM_CODEC_NAME = "PCM"

private const val BITS_PER_BYTE = 8

/**
 * 一条音频流的规格：编码、采样率、位宽与声道。
 * 位宽取有效位深；浮点流由 [isFloat] 区分，缺失项为 null。
 */
data class AudioStreamSpec(
    val codec: String?,
    val sampleRate: Int?,
    val bitWidth: Int?,
    val isFloat: Boolean,
    val channels: Int?,
)

/** 线性 PCM 的规格；非线性 PCM 给不出位宽，返回 null */
internal fun pcmStreamSpec(pcmEncoding: Int, sampleRate: Int, channels: Int): AudioStreamSpec? {
    if (!PcmConversion.isLinearPcm(pcmEncoding)) return null
    return AudioStreamSpec(
        codec = PCM_CODEC_NAME,
        sampleRate = sampleRate.takeIf { it > 0 },
        bitWidth = PcmConversion.byteDepth(pcmEncoding) * BITS_PER_BYTE,
        isFloat = isFloatEncoding(pcmEncoding),
        channels = channels.takeIf { it > 0 },
    )
}

/** 解码输出规格：接收器实际收到的 PCM 格式 */
@OptIn(UnstableApi::class)
internal fun decodedStreamSpecOf(format: Format): AudioStreamSpec? =
    pcmStreamSpec(format.pcmEncoding, format.sampleRate, format.channelCount)

@OptIn(UnstableApi::class)
private fun isFloatEncoding(pcmEncoding: Int): Boolean = when (pcmEncoding) {
    C.ENCODING_PCM_FLOAT,
    C.ENCODING_PCM_FLOAT_BIG_ENDIAN,
    C.ENCODING_PCM_DOUBLE,
    C.ENCODING_PCM_DOUBLE_BIG_ENDIAN -> true

    else -> false
}
