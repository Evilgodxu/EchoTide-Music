package com.yichao.evilgodxu.data.music.playback.aac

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

private const val NUM_INPUT_BUFFERS = 8
private const val NUM_OUTPUT_BUFFERS = 8
private const val MAX_FRAME_BYTES = 8192

/** AAC-LC 的进程内解码；HE-AAC、缺 csd 或声道数不支持时交给系统解码器。 */
@OptIn(UnstableApi::class)
internal class AacAudioRenderer(
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
) : DecoderAudioRenderer<AacDecoder>(eventHandler, eventListener, audioSink) {

    override fun getName(): String = NAME

    override fun supportsFormatInternal(format: Format): Int {
        if (!MimeTypes.AUDIO_AAC.equals(format.sampleMimeType, ignoreCase = true)) {
            return C.FORMAT_UNSUPPORTED_TYPE
        }
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) {
            return C.FORMAT_UNSUPPORTED_DRM
        }
        val config = configOf(format) ?: return C.FORMAT_UNSUPPORTED_TYPE
        val probe = Util.getPcmFormat(
            outputEncodingFor(config).pcmEncoding(),
            config.channelCount,
            config.sampleRate,
        )
        return if (sinkSupportsFormat(probe)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): AacDecoder {
        val config = configOf(format) ?: throw AacDecoderException("AAC ASC 缺失或无法解析")
        return AacDecoder(
            channelCount = config.channelCount,
            sampleRate = config.sampleRate,
            outputEncoding = outputEncodingFor(config),
            numInputBuffers = NUM_INPUT_BUFFERS,
            numOutputBuffers = NUM_OUTPUT_BUFFERS,
            maxInputBufferSize = format.maxInputSize.takeIf { it != Format.NO_VALUE }
                ?: MAX_FRAME_BYTES,
        )
    }

    override fun getOutputFormat(decoder: AacDecoder): Format = Util.getPcmFormat(
        decoder.outputEncoding.pcmEncoding(),
        decoder.channelCount,
        decoder.sampleRate,
    )

    private fun outputEncodingFor(config: AacSpecificConfig): PcmEncoding {
        val floatFormat = Util.getPcmFormat(
            C.ENCODING_PCM_FLOAT,
            config.channelCount,
            config.sampleRate,
        )
        if (getSinkFormatSupport(floatFormat) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY) {
            return PcmEncoding.FLOAT
        }
        return PcmEncoding.INT16
    }

    private fun configOf(format: Format): AacSpecificConfig? =
        format.initializationData.firstOrNull()?.let(AacSpecificConfig::parse)

    private companion object {
        const val NAME = "AacAudioRenderer"
    }
}
