package com.yichao.evilgodxu.data.music.playback.opus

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

/** 单个 Opus 包的上限（RFC 6716：1275 字节），多帧包也在此内 */
private const val MAX_PACKET_BYTES = 1275

/**
 * Opus（Ogg Opus）的进程内解码。
 *
 * 解码核固定输出 48 kHz；csd 是 OpusHead，用来取声道数、预跳过与输出增益。
 * 平台解码器同样能吃 Opus，本渲染器排在它之前；多流映射或损坏按不支持回退。
 */
@OptIn(UnstableApi::class)
internal class OpusAudioRenderer(
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
) : DecoderAudioRenderer<OpusDecoder>(eventHandler, eventListener, audioSink) {

    override fun getName(): String = NAME

    override fun supportsFormatInternal(format: Format): Int {
        if (!MimeTypes.AUDIO_OPUS.equals(format.sampleMimeType, ignoreCase = true)) {
            return C.FORMAT_UNSUPPORTED_TYPE
        }
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) {
            return C.FORMAT_UNSUPPORTED_DRM
        }
        val csd = format.initializationData.firstOrNull()
            ?: return C.FORMAT_UNSUPPORTED_SUBTYPE
        if (!OpusNativeDecoder.isSupported(format.channelCount, csd)) {
            return C.FORMAT_UNSUPPORTED_SUBTYPE
        }
        val probe = Util.getPcmFormat(
            outputEncodingFor(format).pcmEncoding(),
            format.channelCount,
            OpusNativeDecoder.OUTPUT_SAMPLE_RATE,
        )
        return if (sinkSupportsFormat(probe)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): OpusDecoder {
        val csd = format.initializationData.firstOrNull()
            ?: throw OpusDecoderException("Opus 缺少 OpusHead")
        if (!OpusNativeDecoder.isSupported(format.channelCount, csd)) {
            throw OpusDecoderException("Opus 头部不在支持范围")
        }
        return OpusDecoder(
            channelCount = format.channelCount,
            outputEncoding = outputEncodingFor(format),
            numInputBuffers = NUM_INPUT_BUFFERS,
            numOutputBuffers = NUM_OUTPUT_BUFFERS,
            maxInputBufferSize = format.maxInputSize.takeIf { it != Format.NO_VALUE }
                ?: MAX_PACKET_BYTES,
            csd = csd,
        )
    }

    override fun getOutputFormat(decoder: OpusDecoder): Format = Util.getPcmFormat(
        decoder.outputEncoding.pcmEncoding(),
        decoder.channelCount,
        OpusNativeDecoder.OUTPUT_SAMPLE_RATE,
    )

    /**
     * 浮点优先且须接收器直接受理，同 MediaCodec；
     * 不受理则退回 16 位整型，这也是平台解码器对 Opus 的输出口径。
     */
    private fun outputEncodingFor(format: Format): PcmEncoding {
        val floatFormat = Util.getPcmFormat(
            C.ENCODING_PCM_FLOAT,
            format.channelCount,
            OpusNativeDecoder.OUTPUT_SAMPLE_RATE,
        )
        if (getSinkFormatSupport(floatFormat) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY) {
            return PcmEncoding.FLOAT
        }
        return PcmEncoding.INT16
    }

    private companion object {
        const val NAME = "OpusAudioRenderer"
    }
}
