package com.yichao.evilgodxu.data.music.playback

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.yichao.evilgodxu.data.music.playback.aac.AacAudioRenderer
import com.yichao.evilgodxu.data.music.playback.alac.AlacAudioRenderer
import com.yichao.evilgodxu.data.music.playback.flac.FlacAudioRenderer
import com.yichao.evilgodxu.data.music.playback.mp3.Mp3AudioRenderer
import com.yichao.evilgodxu.data.music.playback.opus.OpusAudioRenderer
import com.yichao.evilgodxu.data.music.playback.pcm.PcmAudioRenderer

/** 纯音频渲染器装配：只产出音频渲染器，其余类可被 R8 裁掉 */
@OptIn(UnstableApi::class)
internal class AudioOnlyRenderersFactory(
    private val context: Context,
    private val audioSink: AudioSink,
) : RenderersFactory {

    override fun createRenderers(
        eventHandler: Handler,
        videoRendererEventListener: VideoRendererEventListener,
        audioRendererEventListener: AudioRendererEventListener,
        textRendererOutput: TextOutput,
        metadataRendererOutput: MetadataOutput,
    ): Array<Renderer> = arrayOf(
        // 进程内解码一律排在系统之前：缺 csd、参数不支持或接收器不收该输出时，
        // supportsFormatInternal 返回不支持，轨道自动落到下面的系统解码器
        FlacAudioRenderer(eventHandler, audioRendererEventListener, audioSink),
        AlacAudioRenderer(eventHandler, audioRendererEventListener, audioSink),
        Mp3AudioRenderer(eventHandler, audioRendererEventListener, audioSink),
        OpusAudioRenderer(eventHandler, audioRendererEventListener, audioSink),
        // AAC 排在系统解码器之前；裸 ADTS 流与缺 csd 的情况仍交给系统
        AacAudioRenderer(eventHandler, audioRendererEventListener, audioSink),
        // 未压缩 PCM 直通，不依赖系统 audio/raw 解码器
        PcmAudioRenderer(eventHandler, audioRendererEventListener, audioSink),
        MediaCodecAudioRenderer(
            context,
            DefaultMediaCodecAdapterFactory(context),
            // 安卓 17 起系统进程内解码器优先，自建核接不下的格式也不再多走一趟跨进程
            InProcessPreferredMediaCodecSelector,
            // 不做解码器回退，与默认值一致
            false,
            eventHandler,
            audioRendererEventListener,
            audioSink,
        ),
    )
}
