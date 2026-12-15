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

// 编解码缓冲各 8 帧，解码与输出互不等待
private const val NUM_INPUT_BUFFERS = 8
private const val NUM_OUTPUT_BUFFERS = 8

/** 单个访问单元字节数上限：容器没给 maxInputSize 时按 320 kbps 双声道留足余量 */
private const val MAX_FRAME_BYTES = 8192

/**
 * AAC（LC / HE-AAC / HE-AACv2 / LD / ELD / USAC）的进程内解码。
 *
 * 排在系统解码器之前。码流参数来自容器的 csd（AudioSpecificConfig），裸 ADTS 流
 * 按帧头自带的参数开核；两者都不成立时返回不支持，轨道自动落到下面的系统解码器。
 * 解码核是定点实现，输出按 16 位交给 PcmWriter 统一补齐。
 */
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
        val csd = format.initializationData.firstOrNull()
        if (!AacSpecificConfig.isSupported(csd)) {
            return C.FORMAT_UNSUPPORTED_SUBTYPE
        }
        if (format.channelCount !in 1..8) return C.FORMAT_UNSUPPORTED_SUBTYPE
        val probe = Util.getPcmFormat(
            outputEncodingFor(format).pcmEncoding(),
            format.channelCount,
            format.sampleRate,
        )
        return if (sinkSupportsFormat(probe)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): AacDecoder {
        val csd = format.initializationData.firstOrNull()
        if (!AacSpecificConfig.isSupported(csd) || csd == null) {
            throw AacDecoderException("AAC 缺少可识别的 csd")
        }
        return AacDecoder(
            channelCount = format.channelCount,
            sampleRate = format.sampleRate,
            outputEncoding = outputEncodingFor(format),
            csd = csd,
            encoderDelaySamples = format.encoderDelay,
            numInputBuffers = NUM_INPUT_BUFFERS,
            numOutputBuffers = NUM_OUTPUT_BUFFERS,
            maxInputBufferSize = format.maxInputSize.takeIf { it != Format.NO_VALUE }
                ?: MAX_FRAME_BYTES,
        )
    }

    /**
     * 首帧解出后以核内报告的实际采样率与声道数为准：HE-AAC 的 SBR 生效会翻倍，
     * 容器声明偶尔是核心采样率。
     */
    override fun getOutputFormat(decoder: AacDecoder): Format = Util.getPcmFormat(
        decoder.outputEncoding.pcmEncoding(),
        decoder.actualChannelCount,
        decoder.actualSampleRate,
    )

    /**
     * 浮点优先且须接收器直接受理，同 MediaCodec；
     * 不受理则退回 16 位整型——解码核本身就是 16 位定点，这一档没有二次量化。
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
        const val NAME = "AacAudioRenderer"
    }
}