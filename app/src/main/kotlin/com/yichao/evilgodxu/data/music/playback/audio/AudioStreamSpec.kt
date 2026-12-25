package com.yichao.evilgodxu.data.music.playback.audio
/** PCM 流的展示名，与容器格式名同处一行 */
internal const val PCM_CODEC_NAME = "PCM"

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