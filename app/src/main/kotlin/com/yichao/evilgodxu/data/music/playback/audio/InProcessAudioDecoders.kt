package com.yichao.evilgodxu.data.music.playback.audio
import android.media.MediaCodec
import android.os.Build

/**
 * 平台进程内音频解码器。
 *
 * 安卓 17（API 37）起系统把这些解码器放进应用进程，省掉每帧的跨进程往返；
 * FLAC 与 MP3 要到 37.2 才随系统更新补上。自建解码核能接的格式一律优先用自建核，
 * 此处只服务落到系统解码器的那些格式（如 AAC），以及自建核接不下时的回退。
 */
internal object InProcessAudioDecoders {

    /** 进程内音频解码器自 Android 17 起提供 */
    private const val MIN_API = 37

    /** MIME 到进程内组件名的对照 */
    private val NAMES = mapOf(
        "audio/opus" to "c2.android.inproc.opus.decoder",
        "audio/mp4a-latm" to "c2.android.inproc.aac.decoder",
        "audio/flac" to "c2.android.inproc.flac.decoder",
        "audio/mpeg" to "c2.android.inproc.mp3.decoder",
    )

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
}