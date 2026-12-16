package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AmrStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MpegLayer
import com.yichao.evilgodxu.data.music.playback.container.OpusStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.VorbisStreamFormat
import com.yichao.evilgodxu.data.music.playback.aac.AacNativeDecoder
import com.yichao.evilgodxu.data.music.playback.alac.AlacNativeDecoder
import com.yichao.evilgodxu.data.music.playback.alac.AlacSpecificConfig
import com.yichao.evilgodxu.data.music.playback.flac.FlacNativeDecoder
import com.yichao.evilgodxu.data.music.playback.flac.FlacSpecificConfig
import com.yichao.evilgodxu.data.music.playback.mp3.Mp3NativeDecoder
import com.yichao.evilgodxu.data.music.playback.opus.OpusNativeDecoder

/** 一条已打开条目的解码器及其期望写出编码 */
internal class DecoderAssembly(
    val decoder: InProcessDecoder,
    val outputEncoding: PcmEncoding,
)

/** 按容器规格装配解码器；不接管的格式返回 null */
internal fun interface ContainerDecoderFactory {
    fun create(format: AudioStreamFormat): DecoderAssembly?
}

/**
 * 进程内解码核的装配：有自研核的格式优先走自研核，不依赖系统编解码器。
 *
 * 写出编码按源精度选取：有损格式（AAC/MP3/Opus）统一浮点交出，整数无损与 PCM 保留源位深；
 * 进一步的目标编码转换与增益由写出端负责。Vorbis、AMR 与 MPEG Layer I/II 落到系统解码器回退，输出 16 位整型。
 */
internal object InProcessDecoderFactory : ContainerDecoderFactory {

    override fun create(format: AudioStreamFormat): DecoderAssembly? = when (format) {
        is PcmStreamFormat -> DecoderAssembly(
            PcmPacketDecoder(format),
            pcmOutputEncoding(format.sampleFormat),
        )

        is FlacStreamFormat -> DecoderAssembly(
            FlacNativeDecoder(
                FlacSpecificConfig(
                    sampleRate = format.sampleRate,
                    channelCount = format.channelCount,
                    bitsPerSample = format.bitsPerSample,
                    minBlockSize = format.minBlockSize,
                    maxBlockSize = format.maxBlockSize,
                    totalSamples = format.totalSamples,
                )
            ),
            integerOutputEncoding(format.bitsPerSample),
        )

        is AacStreamFormat -> DecoderAssembly(
            AacNativeDecoder(
                csd = format.audioSpecificConfig,
                sampleRate = format.sampleRate,
                declaredChannels = format.channelCount,
            ),
            PcmEncoding.FLOAT,
        )

        is Mp3StreamFormat -> {
            // 自研核只解 MPEG Layer III；Layer I/II 交给系统解码器回退
            if (format.layer != MpegLayer.Layer3) {
                createSystemDecoder(format)
            } else {
                DecoderAssembly(
                    Mp3NativeDecoder(format.sampleRate, format.channelCount),
                    PcmEncoding.FLOAT,
                )
            }
        }

        is OpusStreamFormat -> {
            val head = format.toOpusHead()
            if (!OpusNativeDecoder.isSupported(format.channelCount, head)) {
                null
            } else {
                DecoderAssembly(
                    OpusNativeDecoder(
                        streamChannels = format.channelCount,
                        csd = head,
                    ),
                    PcmEncoding.FLOAT,
                )
            }
        }

        is AlacStreamFormat -> DecoderAssembly(
            AlacNativeDecoder(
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
            ),
            alacOutputEncoding(format.bitDepth),
        )

        is VorbisStreamFormat, is AmrStreamFormat -> createSystemDecoder(format)
    }

    /** 没有自研核的格式落到系统解码器；设备不支持该 MIME 时返回 null，由打开方报无可用解码器 */
    private fun createSystemDecoder(format: AudioStreamFormat): DecoderAssembly? {
        val spec = systemDecoderSpecFor(format) ?: return null
        return try {
            DecoderAssembly(MediaCodecInProcessDecoder(spec), PcmEncoding.INT16)
        } catch (_: Exception) {
            null
        }
    }

    private fun pcmOutputEncoding(sampleFormat: PcmSampleFormat): PcmEncoding = when (sampleFormat) {
        PcmSampleFormat.Unsigned8, PcmSampleFormat.Signed16 -> PcmEncoding.INT16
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