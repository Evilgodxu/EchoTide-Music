package com.yichao.evilgodxu.ui.component.player

import com.yichao.evilgodxu.data.music.playback.AudioSignalPathFormat
import com.yichao.evilgodxu.data.music.playback.audio.AudioStreamSpec
import com.yichao.evilgodxu.utils.formatSampleRateKHz

/** 规格各段之间的间隔号；kHz 里的小数点不与之混读 */
private const val SPEC_SEPARATOR = " · "

/**
 * 流规格单行：编码 · 采样率 · 位宽 · 声道。
 * 浮点写作 float32；缺失项跳过，整段为空返回 null。
 */
internal fun audioStreamLabel(spec: AudioStreamSpec): String? {
    val sampleRate = spec.sampleRate?.let { "${formatSampleRateKHz(it)} kHz" }
    val bitWidth = spec.bitWidth?.let { width -> if (spec.isFloat) "float$width" else "$width bit" }
    val channels = spec.channels?.let { "$it ch" }
    return listOfNotNull(spec.codec?.takeIf { it.isNotBlank() }, sampleRate, bitWidth, channels)
        .joinToString(SPEC_SEPARATOR)
        .takeIf { it.isNotBlank() }
}

/** 源格式统一成与解码、输出同一口径，三行才看得出在哪一环变了 */
internal fun AudioSignalPathFormat.toStreamSpec(): AudioStreamSpec = AudioStreamSpec(
    codec = format?.takeIf { it.isNotBlank() },
    sampleRate = sampleRate,
    bitWidth = bitDepth,
    isFloat = false,
    channels = channels,
)
