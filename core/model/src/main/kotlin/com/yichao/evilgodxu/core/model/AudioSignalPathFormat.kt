package com.yichao.evilgodxu.core.model


// 当前曲目音频格式，读不到为 null，不用默认值
data class AudioSignalPathFormat(
    val format: String?,
    val sampleRate: Int?,
    val outputRate: Int?,
    val bitDepth: Int?,
    val channels: Int?,
    val bitrate: Int?,
)
