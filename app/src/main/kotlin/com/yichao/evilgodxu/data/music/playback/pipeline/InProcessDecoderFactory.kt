package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.audio.bitDepth
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.NativeCodec
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.core.DecoderAssembly
import com.yichao.evilgodxu.data.music.playback.container.AiffCompressedStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.ApeStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MpegLayer
import com.yichao.evilgodxu.data.music.playback.container.OpusStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.aac.AacNativeDecoder
import com.yichao.evilgodxu.data.music.playback.alac.AlacNativeDecoder
import com.yichao.evilgodxu.data.music.playback.alac.AlacSpecificConfig
import com.yichao.evilgodxu.data.music.playback.ape.ApeNativeDecoder
import com.yichao.evilgodxu.data.music.playback.flac.FlacNativeDecoder
import com.yichao.evilgodxu.data.music.playback.flac.FlacSpecificConfig
import com.yichao.evilgodxu.data.music.playback.mp3.Mp3NativeDecoder
import com.yichao.evilgodxu.data.music.playback.pcm.PcmNativeDecoder
import com.yichao.evilgodxu.data.music.playback.opus.OpusNativeDecoder
import com.yichao.evilgodxu.utils.ignoreFailure

/** 按容器规格装配解码器；不接管的格式返回 null */
internal fun interface ContainerDecoderFactory {
    fun create(format: AudioStreamFormat): DecoderAssembly?
}

/** 解码器优先级：自研核优先（默认）或平台 MediaCodec 优先 */
internal enum class DecoderPriority {
    NATIVE_FIRST,
    PLATFORM_FIRST,
}

/**
 * 进程内解码核的装配：默认自研核优先，平台 MediaCodec 作为可用路径保留。
 *
 * - [DecoderPriority.NATIVE_FIRST]：有自研核的格式先建自研核；自研核建不起来或解码失败时切到平台解码器续解；
 * - [DecoderPriority.PLATFORM_FIRST]：所有压缩格式先走平台解码器，平台不支持或解码失败时切回自研核；
 * - 线性 PCM 由进程内直通解码，不经 MediaCodec。
 *
 * 写出编码按首选解码器选取：有损格式（AAC/MP3/Opus）自研核交浮点；平台解码器同样按浮点要，
 * 平台肯给就给 float，不肯给由 [MediaCodecInProcessDecoder] 就地升采样到 float，链路上不落 16 位。
 * 整数无损与 PCM 保留源位深。回退解码器的写出端统一按装配时的编码转码。
 */
internal object InProcessDecoderFactory : ContainerDecoderFactory {

    override fun create(format: AudioStreamFormat): DecoderAssembly =
        create(format, DecoderPriority.NATIVE_FIRST)

    fun create(format: AudioStreamFormat, priority: DecoderPriority): DecoderAssembly {
        if (format is PcmStreamFormat) {
            return DecoderAssembly(PcmNativeDecoder.forLinear(format), pcmOutputEncoding(format.sampleFormat))
        }
        return when (priority) {
            DecoderPriority.NATIVE_FIRST -> nativeFirstAssembly(format)
            DecoderPriority.PLATFORM_FIRST -> platformFirstAssembly(format)
        }
    }

    private fun nativeFirstAssembly(format: AudioStreamFormat): DecoderAssembly {
        val native = createNative(format)
        val platform = { createSystemDecoder(format) }
        if (native != null) {
            val decoder = if (systemDecoderSpecFor(format) != null) {
                FallbackInProcessDecoder(native, platform)
            } else {
                native
            }
            return DecoderAssembly(decoder, nativeOutputEncoding(format))
        }
        val fallback = platform() ?: unsupported(format)
        return DecoderAssembly(fallback, PcmEncoding.FLOAT)
    }

    private fun platformFirstAssembly(format: AudioStreamFormat): DecoderAssembly {
        val platform = createSystemDecoder(format)
        val native = { createNative(format) }
        if (platform != null) {
            val decoder = if (supportsNative(format)) {
                FallbackInProcessDecoder(platform, native)
            } else {
                platform
            }
            return DecoderAssembly(decoder, PcmEncoding.FLOAT)
        }
        val fallback = native() ?: unsupported(format)
        return DecoderAssembly(fallback, nativeOutputEncoding(format))
    }

    private fun unsupported(format: AudioStreamFormat): Nothing =
        throw IllegalArgumentException("没有可用解码器：${format::class.simpleName}")

    private fun supportsNative(format: AudioStreamFormat): Boolean = when (format) {
        is PcmStreamFormat -> true
        is AiffCompressedStreamFormat -> true
        is FlacStreamFormat, is AlacStreamFormat, is ApeStreamFormat -> true
        // 有损核只在开关打开时才在 so 里，默认包一律按「没有自研核」处理
        is AacStreamFormat -> NativeCodec.lossyCodecsBuilt
        is Mp3StreamFormat -> NativeCodec.lossyCodecsBuilt && format.layer == MpegLayer.Layer3
        is OpusStreamFormat -> NativeCodec.lossyCodecsBuilt &&
            OpusNativeDecoder.isSupported(format.channelCount, format.toOpusHead())
        else -> false
    }

    /** 自研核解码器；格式没有自研核、未编进本包或不支持该参数时返回 null */
    private fun createNative(format: AudioStreamFormat): InProcessDecoder? = try {
        when (format) {
            is PcmStreamFormat -> PcmNativeDecoder.forLinear(format)
            is AiffCompressedStreamFormat -> PcmNativeDecoder.forCompressed(format)
            is ApeStreamFormat -> ApeNativeDecoder(format)
            is FlacStreamFormat -> FlacNativeDecoder(
                FlacSpecificConfig(
                    sampleRate = format.sampleRate,
                    channelCount = format.channelCount,
                    bitsPerSample = format.bitsPerSample,
                    minBlockSize = format.minBlockSize,
                    maxBlockSize = format.maxBlockSize,
                    totalSamples = format.totalSamples,
                )
            )
            is AacStreamFormat -> if (NativeCodec.lossyCodecsBuilt) {
                AacNativeDecoder(
                    csd = format.audioSpecificConfig,
                    sampleRate = format.sampleRate,
                    declaredChannels = format.channelCount,
                )
            } else {
                null
            }
            is Mp3StreamFormat -> if (format.layer == MpegLayer.Layer3 && NativeCodec.lossyCodecsBuilt) {
                Mp3NativeDecoder(format.sampleRate, format.channelCount)
            } else {
                null
            }
            is OpusStreamFormat -> {
                val head = format.toOpusHead()
                if (NativeCodec.lossyCodecsBuilt && OpusNativeDecoder.isSupported(format.channelCount, head)) {
                    OpusNativeDecoder(streamChannels = format.channelCount, csd = head)
                } else {
                    null
                }
            }
            is AlacStreamFormat -> AlacNativeDecoder(
                AlacSpecificConfig(
                    frameLength = format.frameLength,
                    bitDepth = format.bitDepth,
                    pb = format.pb,
                    mb = format.mb,
                    kb = format.kb,
                    channelCount = format.channelCount,
                    maxFrameBytes = format.maxFrameBytes,
                    sampleRate = format.sampleRate,
                )
            )
            else -> null
        }
    } catch (_: RuntimeException) {
        null
    }

    /** 平台解码器；设备不支持该 MIME 或建解码器失败时返回 null */
    private fun createSystemDecoder(format: AudioStreamFormat): InProcessDecoder? {
        val spec = systemDecoderSpecFor(format) ?: return null
        return try {
            MediaCodecInProcessDecoder(spec)
        } catch (_: Exception) {
            null
        }
    }

    private fun nativeOutputEncoding(format: AudioStreamFormat): PcmEncoding = when (format) {
        is PcmStreamFormat -> pcmOutputEncoding(format.sampleFormat)
        is AiffCompressedStreamFormat -> PcmEncoding.INT16
        is FlacStreamFormat -> integerOutputEncoding(format.bitsPerSample)
        is ApeStreamFormat -> integerOutputEncoding(format.bitsPerSample)
        is AacStreamFormat -> PcmEncoding.FLOAT
        is Mp3StreamFormat -> PcmEncoding.FLOAT
        is OpusStreamFormat -> PcmEncoding.FLOAT
        is AlacStreamFormat -> alacOutputEncoding(format.bitDepth)
        else -> PcmEncoding.INT16
    }

    private fun pcmOutputEncoding(sampleFormat: PcmSampleFormat): PcmEncoding = when (sampleFormat) {
        PcmSampleFormat.Unsigned8, PcmSampleFormat.Signed8, PcmSampleFormat.Signed16 -> PcmEncoding.INT16
        PcmSampleFormat.Signed24 -> PcmEncoding.INT24
        PcmSampleFormat.Signed32 -> PcmEncoding.INT32
        PcmSampleFormat.Float32, PcmSampleFormat.Float64 -> PcmEncoding.FLOAT
    }

    private fun integerOutputEncoding(bitsPerSample: Int): PcmEncoding = when {
        bitsPerSample > 24 -> PcmEncoding.INT32
        bitsPerSample > 16 -> PcmEncoding.INT24
        else -> PcmEncoding.INT16
    }

    private fun alacOutputEncoding(bitDepth: Int): PcmEncoding = when (bitDepth) {
        32 -> PcmEncoding.INT32
        24, 20 -> PcmEncoding.INT24
        else -> PcmEncoding.INT16
    }
}

/**
 * 带回退的解码器：首选解码器解码抛错时就地切到备用解码器并重解当前包，后续一直走备用。
 * 展示名、声道/采样率随当前生效的解码器；写出端统一按外部传入的编码转码。
 */
internal class FallbackInProcessDecoder(
    primary: InProcessDecoder,
    private val fallbackFactory: () -> InProcessDecoder?,
) : InProcessDecoder {

    private var active: InProcessDecoder = primary
    private var fallback: InProcessDecoder? = null

    override val decoderName: String
        get() = active.decoderName

    override val channelCount: Int
        get() = active.channelCount

    override val sampleRate: Int
        get() = active.sampleRate

    override val outputSampleRate: Int
        get() = active.outputSampleRate

    override val sampleCount: Int
        get() = active.sampleCount

    override fun decode(data: ByteArray, length: Int) {
        try {
            active.decode(data, length)
        } catch (failure: RuntimeException) {
            if (!switchToFallback()) throw failure
            active.decode(data, length)
        }
    }

    override fun decodeSkippingCorrupt(data: ByteArray, length: Int) {
        try {
            active.decodeSkippingCorrupt(data, length)
        } catch (failure: RuntimeException) {
            if (!switchToFallback()) throw failure
            active.decodeSkippingCorrupt(data, length)
        }
    }

    override fun frameByteCount(encoding: PcmEncoding): Int = active.frameByteCount(encoding)

    override fun writePcm(out: java.nio.ByteBuffer, encoding: PcmEncoding): Int = active.writePcm(out, encoding)

    override fun close() {
        ignoreFailure { active.close() }
        fallback?.let { if (it !== active) ignoreFailure { it.close() } }
    }

    private fun switchToFallback(): Boolean {
        val next = try {
            fallbackFactory()
        } catch (_: RuntimeException) {
            null
        } ?: return false
        ignoreFailure { active.close() }
        fallback = next
        active = next
        return true
    }
}