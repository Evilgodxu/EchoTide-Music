package com.yichao.evilgodxu.data.music.playback.mp3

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

/** 单帧字节数上限：320 kbps / 32 kHz 的 Layer III 帧再加填充位 */
private const val MAX_FRAME_BYTES = 1441

/**
 * MP3（MPEG-1/2/2.5 Layer III）的进程内解码。
 *
 * 平台解码器在另一个进程里，每帧一次 IPC；本渲染器排在它之前。参数全部来自容器，
 * 没有 csd 也不需要有；帧头版本或采样率不在支持范围时返回不支持，交给系统解码器。
 */
@OptIn(UnstableApi::class)
internal class Mp3AudioRenderer(
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
) : DecoderAudioRenderer<Mp3Decoder>(eventHandler, eventListener, audioSink) {

    override fun getName(): String = NAME

    override fun supportsFormatInternal(format: Format): Int {
        if (!MimeTypes.AUDIO_MPEG.equals(format.sampleMimeType, ignoreCase = true)) {
            return C.FORMAT_UNSUPPORTED_TYPE
        }
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) {
            return C.FORMAT_UNSUPPORTED_DRM
        }
        // 只有 MPEG-1/2/2.5 的九个采样率成立，其余是坏头部
        if (!Mp3NativeDecoder.isSupported(format.sampleRate, format.channelCount)) {
            return C.FORMAT_UNSUPPORTED_SUBTYPE
        }
        val probe = Util.getPcmFormat(
            outputEncodingFor(format).pcmEncoding(),
            format.channelCount,
            format.sampleRate,
        )
        return if (sinkSupportsFormat(probe)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): Mp3Decoder {
        if (!Mp3NativeDecoder.isSupported(format.sampleRate, format.channelCount)) {
            throw Mp3DecoderException("MP3 流参数不在支持范围")
        }
        return Mp3Decoder(
            channelCount = format.channelCount,
            sampleRate = format.sampleRate,
            outputEncoding = outputEncodingFor(format),
            numInputBuffers = NUM_INPUT_BUFFERS,
            numOutputBuffers = NUM_OUTPUT_BUFFERS,
            maxInputBufferSize = format.maxInputSize.takeIf { it != Format.NO_VALUE }
                ?: MAX_FRAME_BYTES,
        )
    }

    override fun getOutputFormat(decoder: Mp3Decoder): Format = Util.getPcmFormat(
        decoder.outputEncoding.pcmEncoding(),
        decoder.channelCount,
        decoder.sampleRate,
    )

    /**
     * 浮点优先且须接收器直接受理，同 MediaCodec；
     * 不受理则退回 16 位整型，这也是平台解码器对 MP3 的输出口径。
     */
    private fun outputEncodingFor(format: Format): PcmEncoding {
        val floatFormat = Util.getPcmFormat(
            C.ENCODING_PCM_FLOAT,
            format.channelCount,
            format.sampleRate,
        )
        if (getSinkFormatSupport(floatFormat) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY) {
            return PcmEncoding.FLOAT
        }
        return PcmEncoding.INT16
    }

    private companion object {
        const val NAME = "Mp3AudioRenderer"
    }
}
