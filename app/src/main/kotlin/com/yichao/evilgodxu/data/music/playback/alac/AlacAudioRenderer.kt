package com.yichao.evilgodxu.data.music.playback.alac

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
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.codec.pcmEncoding

// 编解码缓冲各 8 帧，解码与输出互不等待
private const val NUM_INPUT_BUFFERS = 8
private const val NUM_OUTPUT_BUFFERS = 8

/**
 * ALAC 的进程内解码。
 *
 * 与 FLAC 同一策略：排在系统解码器之前，取不到 cookie（或参数不支持、接收器不收该输出）
 * 时返回不支持，由系统解码器兜底。输出取源码位深的整型，不经浮点中转
 */
@OptIn(UnstableApi::class)
internal class AlacAudioRenderer(
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
) : DecoderAudioRenderer<AlacDecoder>(eventHandler, eventListener, audioSink) {

    override fun getName(): String = NAME

    override fun supportsFormatInternal(format: Format): Int {
        if (!MimeTypes.AUDIO_ALAC.equals(format.sampleMimeType, ignoreCase = true)) {
            return C.FORMAT_UNSUPPORTED_TYPE
        }
        // 无 cookie 解不出帧，不接管，也不猜参数
        val config = configOf(format) ?: return C.FORMAT_UNSUPPORTED_TYPE
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) {
            return C.FORMAT_UNSUPPORTED_DRM
        }
        val probe = Util.getPcmFormat(
            outputEncodingFor(config).pcmEncoding(),
            config.channelCount,
            config.sampleRate,
        )
        return if (sinkSupportsFormat(probe)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): AlacDecoder {
        val config = configOf(format) ?: throw AlacDecoderException("ALAC magic cookie 缺失或无法解析")
        return AlacDecoder(
            config = config,
            outputEncoding = outputEncodingFor(config),
            numInputBuffers = NUM_INPUT_BUFFERS,
            numOutputBuffers = NUM_OUTPUT_BUFFERS,
            maxInputBufferSize = format.maxInputSize.takeIf { it != Format.NO_VALUE }
                ?: config.maxFrameBytes,
        )
    }

    override fun getOutputFormat(decoder: AlacDecoder): Format = Util.getPcmFormat(
        decoder.outputEncoding.pcmEncoding(),
        decoder.channelCount,
        decoder.sampleRate,
    )

    /**
     * 源即整型，按源码位深直出整型；20 位按 24 位写。
     * 解码核本就在整型域，绕开浮点既省一次往返，也让独占链路能整型零拷贝直送。
     */
    private fun outputEncodingFor(config: AlacSpecificConfig): PcmEncoding =
        when (config.bitDepth) {
            32 -> PcmEncoding.INT32
            24, 20 -> PcmEncoding.INT24
            else -> PcmEncoding.INT16
        }

    /** ALAC 参数随容器下发，取首段初始化数据 */
    private fun configOf(format: Format): AlacSpecificConfig? =
        format.initializationData.firstOrNull()?.let(AlacSpecificConfig::parse)

    private companion object {
        const val NAME = "AlacAudioRenderer"
    }
}
