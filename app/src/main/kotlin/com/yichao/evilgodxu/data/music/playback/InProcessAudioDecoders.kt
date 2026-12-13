package com.yichao.evilgodxu.data.music.playback

import android.media.MediaCodec
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * 平台进程内音频解码器。
 *
 * 安卓 17（API 37）起系统把这些解码器放进应用进程，省掉每帧的跨进程往返；
 * FLAC 与 MP3 要到 37.2 才随系统更新补上。自建解码核能接的格式一律优先用自建核，
 * 此处只服务落到系统解码器的那些格式（如 AAC），以及自建核接不下时的回退。
 */
@OptIn(UnstableApi::class)
internal object InProcessAudioDecoders {

    /** 进程内音频解码器自 Android 17 起提供 */
    private const val MIN_API = 37

    /** MIME 到进程内组件名的对照 */
    private val NAMES = mapOf(
        MimeTypes.AUDIO_OPUS to "c2.android.inproc.opus.decoder",
        MimeTypes.AUDIO_AAC to "c2.android.inproc.aac.decoder",
        MimeTypes.AUDIO_FLAC to "c2.android.inproc.flac.decoder",
        MimeTypes.AUDIO_MPEG to "c2.android.inproc.mp3.decoder",
    )

    private val COMPONENT_NAMES = NAMES.values.toSet()

    /** 本机是否已提供进程内解码器 */
    private val available: Boolean get() = Build.VERSION.SDK_INT >= MIN_API

    /**
     * 建系统解码器：进程内组件在就取它，失败或没有则按类型取默认。
     * 调用方按自己的错误口径处理抛出的异常。
     */
    fun create(mimeType: String): MediaCodec {
        if (available) {
            val name = NAMES[mimeType]
            if (name != null) {
                runCatching { MediaCodec.createByCodecName(name) }.getOrNull()?.let { return it }
            }
        }
        return MediaCodec.createDecoderByType(mimeType)
    }

    /** 进程内组件排在候选表最前，其余保持原有顺序 */
    fun isInProcess(componentName: String): Boolean = componentName in COMPONENT_NAMES

    /** 候选表是否按进程内优先重排，供媒体3 的渲染器判据 */
    val enabled: Boolean get() = available
}

/**
 * 媒体3 的解码器选择：安卓 17 起把进程内组件排到最前。
 * 自建解码核能接的格式在上游渲染器顺序里已被接走，此处只影响落到系统解码器的那些。
 */
@OptIn(UnstableApi::class)
internal object InProcessPreferredMediaCodecSelector : MediaCodecSelector {

    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> {
        val infos = MediaCodecSelector.DEFAULT.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder,
        )
        if (!InProcessAudioDecoders.enabled || infos.size < 2) return infos
        return infos.sortedByDescending { InProcessAudioDecoders.isInProcess(it.name) }
    }
}
