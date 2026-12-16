package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.container.AmrStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MpegLayer
import com.yichao.evilgodxu.data.music.playback.container.VorbisStreamFormat

/**
 * 系统解码器（MediaCodec）的回退规格：没有自研解码核的格式才落到这里。
 * 只描述建解码器所需的纯数据，不触碰 Android API，便于脱离设备校验映射。
 */
internal data class SystemDecoderSpec(
    val mime: String,
    val sampleRate: Int,
    val channelCount: Int,
    val codecSpecificData: List<ByteArray> = emptyList(),
)

/**
 * 容器规格到系统解码器规格的映射；仅覆盖自研核不接管的格式：
 * Vorbis（ident/setup 作为 csd-0/csd-1）、AMR-NB/WB、MPEG Layer I/II。
 * 其余（含已由自研核接管的 AAC/FLAC/MP3 Layer III/Opus/ALAC/PCM）返回 null。
 */
internal fun systemDecoderSpecFor(format: AudioStreamFormat): SystemDecoderSpec? = when (format) {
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

    is Mp3StreamFormat -> if (format.layer == MpegLayer.Layer3) {
        null
    } else {
        SystemDecoderSpec(
            mime = MIME_MPEG,
            sampleRate = format.sampleRate,
            channelCount = format.channelCount,
        )
    }

    else -> null
}

internal const val MIME_VORBIS = "audio/vorbis"
internal const val MIME_AMR_NB = "audio/3gpp"
internal const val MIME_AMR_WB = "audio/amr-wb"
internal const val MIME_MPEG = "audio/mpeg"