package com.yichao.evilgodxu.data.music.playback.flac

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
 * FLAC 的进程内解码。
 *
 * 平台有 FLAC 解码器，但它跑在另一个进程里：每帧都要过一次 IPC，还额外拉起那份进程的功耗。
 * 本渲染器在解码器列表里排在 MediaCodec 之前，接管失败（无 STREAMINFO、接收器不收该格式）
 * 时返回不支持，由系统解码器兜底。
 */
@OptIn(UnstableApi::class)
internal class FlacAudioRenderer(
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
) : DecoderAudioRenderer<FlacDecoder>(eventHandler, eventListener, audioSink) {

    override fun getName(): String = NAME

    override fun supportsFormatInternal(format: Format): Int {
        if (!MimeTypes.AUDIO_FLAC.equals(format.sampleMimeType, ignoreCase = true)) {
            return C.FORMAT_UNSUPPORTED_TYPE
        }
        // 无 STREAMINFO 就不知道块长与位深，不接管也不猜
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

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): FlacDecoder {
        val config = configOf(format) ?: throw FlacDecoderException("FLAC STREAMINFO 缺失或无法解析")
        return FlacDecoder(
            config = config,
            outputEncoding = outputEncodingFor(config),
            numInputBuffers = NUM_INPUT_BUFFERS,
            numOutputBuffers = NUM_OUTPUT_BUFFERS,
            maxInputBufferSize = format.maxInputSize.takeIf { it != Format.NO_VALUE }
                ?: (config.maxBlockSize * config.channelCount * Float.SIZE_BYTES + FRAME_OVERHEAD),
        )
    }

    override fun getOutputFormat(decoder: FlacDecoder): Format = Util.getPcmFormat(
        decoder.outputEncoding.pcmEncoding(),
        decoder.channelCount,
        decoder.sampleRate,
    )

    /** 浮点优先且须接收器直接受理，同 MediaCodec；不受理则按源码位深取整型 */
    private fun outputEncodingFor(config: FlacSpecificConfig): PcmEncoding {
        val floatFormat = Util.getPcmFormat(
            C.ENCODING_PCM_FLOAT,
            config.channelCount,
            config.sampleRate,
        )
        if (getSinkFormatSupport(floatFormat) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY) {
            return PcmEncoding.FLOAT
        }
        return when {
            config.bitsPerSample > 24 -> PcmEncoding.INT32
            config.bitsPerSample > 16 -> PcmEncoding.INT24
            else -> PcmEncoding.INT16
        }
    }

    /** FLAC 参数随容器下发，取首段初始化数据 */
    private fun configOf(format: Format): FlacSpecificConfig? =
        format.initializationData.firstOrNull()?.let(FlacSpecificConfig::parse)

    private companion object {
        const val NAME = "FlacAudioRenderer"

        /** 单帧最大字节数的余量：帧头、残差参数与 CRC */
        const val FRAME_OVERHEAD = 64
    }
}
