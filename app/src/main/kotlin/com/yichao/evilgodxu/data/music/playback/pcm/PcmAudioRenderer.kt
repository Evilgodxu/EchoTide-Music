package com.yichao.evilgodxu.data.music.playback.pcm

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.CryptoConfig
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import com.yichao.evilgodxu.data.music.playback.PcmConversion

// 直通只搬字节，无需解码与输出并行的多缓冲
private const val NUM_INPUT_BUFFERS = 4
private const val NUM_OUTPUT_BUFFERS = 4

/**
 * 线性 PCM（WAV 等未压缩音源）的进程内输出。
 *
 * 这类音源不需要解码：交给系统 MediaCodec 反而要依赖设备提供 audio/raw 解码器，
 * 样本还要跨进程走一遍。这里直接搬进接收器，设备缺解码器时也能出声。
 */
@OptIn(UnstableApi::class)
internal class PcmAudioRenderer(
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
) : DecoderAudioRenderer<PcmPassthroughDecoder>(eventHandler, eventListener, audioSink) {

    override fun getName(): String = NAME

    override fun supportsFormatInternal(format: Format): Int {
        if (!MimeTypes.AUDIO_RAW.equals(format.sampleMimeType, ignoreCase = true)) {
            return C.FORMAT_UNSUPPORTED_TYPE
        }
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) {
            return C.FORMAT_UNSUPPORTED_DRM
        }
        if (!PcmConversion.isLinearPcm(format.pcmEncoding)) {
            return C.FORMAT_UNSUPPORTED_SUBTYPE
        }
        if (!sinkSupportsFormat(pcmFormatOf(format))) {
            return C.FORMAT_UNSUPPORTED_SUBTYPE
        }
        return C.FORMAT_HANDLED
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): PcmPassthroughDecoder =
        PcmPassthroughDecoder(
            pcmEncoding = format.pcmEncoding,
            channelCount = format.channelCount,
            sampleRate = format.sampleRate,
            numInputBuffers = NUM_INPUT_BUFFERS,
            numOutputBuffers = NUM_OUTPUT_BUFFERS,
            maxInputBufferSize = format.maxInputSize.takeIf { it != Format.NO_VALUE }
                ?: DEFAULT_MAX_INPUT_SIZE,
        )

    override fun getOutputFormat(decoder: PcmPassthroughDecoder): Format = Util.getPcmFormat(
        decoder.pcmEncoding,
        decoder.channelCount,
        decoder.sampleRate,
    )

    private fun pcmFormatOf(format: Format): Format = Util.getPcmFormat(
        format.pcmEncoding,
        format.channelCount,
        format.sampleRate,
    )

    private companion object {
        const val NAME = "PcmAudioRenderer"

        /** 容器没声明单块上限时的取值，与自建 WAV 提取器一致 */
        const val DEFAULT_MAX_INPUT_SIZE = 64 * 1024
    }
}
