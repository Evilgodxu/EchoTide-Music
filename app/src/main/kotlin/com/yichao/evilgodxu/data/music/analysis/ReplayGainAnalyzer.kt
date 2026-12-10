package com.yichao.evilgodxu.data.music.analysis

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.yichao.evilgodxu.data.music.model.MusicTrack
import android.annotation.SuppressLint
import com.yichao.evilgodxu.data.music.playback.aac.AacNativeDecoder
import com.yichao.evilgodxu.data.music.playback.aac.AacSpecificConfig
import com.yichao.evilgodxu.data.music.playback.alac.AlacNativeDecoder
import com.yichao.evilgodxu.data.music.playback.alac.AlacSpecificConfig
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.flac.FlacNativeDecoder
import com.yichao.evilgodxu.data.music.playback.flac.FlacSpecificConfig
import com.yichao.evilgodxu.data.music.playback.mp3.Mp3NativeDecoder
import com.yichao.evilgodxu.data.music.playback.opus.OpusNativeDecoder
import com.yichao.evilgodxu.data.music.playback.opus.OpusSpecificConfig
import com.yichao.evilgodxu.log.CrashLogManager
import com.yichao.evilgodxu.utils.ignoreFailure
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 整曲解码后交给 LoudnessMeter 统计。
 * 进程内解码优先，自建核不接管时才回退平台解码器。
 * 无有效音频时返回 null。
 */
@SuppressLint("UnsafeOptInUsageError")
internal object ReplayGainAnalyzer {

    private const val MIME_ALAC = "audio/alac"
    private const val CODEC_TIMEOUT_US = 10_000L
    private const val INPUT_POLL_TIMEOUT_US = 0L

    /** 进程内解码的帧缓冲起始容量，超出即扩容 */
    private const val INITIAL_FRAME_BYTES = 64 * 1024

    suspend fun analyze(track: MusicTrack): ReplayGainMeasurement? = withContext(Dispatchers.IO) {
        // 只接受文件路径，URI 由调用方拦
        if (track.path.isBlank()) return@withContext null
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(track.path)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: return@withContext null
            val mediaFormat = extractor.getTrackFormat(trackIndex)
            extractor.selectTrack(trackIndex)
            val mime = mediaFormat.getString(MediaFormat.KEY_MIME) ?: return@withContext null
            val sampleRate = mediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)
            val channels = mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)
            if (sampleRate <= 0 || channels <= 0) return@withContext null

            val sink = DecodingSink(sampleRate)
            // 进程内优先，自建核不接管（无 csd 或参数不支持）才回退平台解码器
            val selfDecoder = inProcessDecoder(mediaFormat, mime)
            decoder = if (selfDecoder == null) openDecoder(mediaFormat, mime) else null
            when {
                selfDecoder != null -> drainInProcess(extractor, selfDecoder, sampleRate, sink)
                decoder != null -> drainCodec(decoder, extractor, channels, sink)
                else -> return@withContext null
            }
            sink.result()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLogManager.logException("ReplayGainAnalyzer", "响度分析失败: 歌曲=${track.title}", e)
            null
        } finally {
            ignoreFailure { decoder?.stop() }
            ignoreFailure { decoder?.release() }
            ignoreFailure { extractor.release() }
        }
    }

    // alac 取不到解码器时自研解码，其余失败
    private fun openDecoder(format: MediaFormat, mime: String): MediaCodec? {
        val codec = try {
            MediaCodec.createDecoderByType(mime)
        } catch (e: Exception) {
            if (mime == MIME_ALAC) return null else throw e
        }
        return try {
            codec.configure(format, null, null, 0)
            codec.start()
            codec
        } catch (e: Exception) {
            ignoreFailure { codec.release() }
            if (mime == MIME_ALAC) null else throw e
        }
    }

    /**
     * 按容器参数选解码核；不认识的格式返回 null，由上层放弃接管。
     * MP3 没有 csd，参数就在 Format 里；其余格式从 csd-0 解析。
     */
    private fun inProcessDecoder(format: MediaFormat, mime: String): InProcessDecoder? {
        if (MediaFormat.MIMETYPE_AUDIO_MPEG.equals(mime, ignoreCase = true)) {
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)
            return if (Mp3NativeDecoder.isSupported(sampleRate, channels)) {
                Mp3NativeDecoder(sampleRate, channels)
            } else {
                null
            }
        }
        val buffer = format.getByteBuffer("csd-0") ?: return null
        val csd = ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) }
        if (MediaFormat.MIMETYPE_AUDIO_AAC.equals(mime, ignoreCase = true)) {
            return AacSpecificConfig.parse(csd)?.let { AacNativeDecoder(it) }
        }
        if (MediaFormat.MIMETYPE_AUDIO_OPUS.equals(mime, ignoreCase = true)) {
            return OpusSpecificConfig.parse(csd)?.let {
                OpusNativeDecoder(it.channelCount, csd = csd)
            }
        }
        AlacSpecificConfig.parse(csd)?.let { return AlacNativeDecoder(it) }
        FlacSpecificConfig.parse(csd)?.let { return FlacNativeDecoder(it) }
        return null
    }

    // 先喂满输入再取空输出，逐块交给响度计
    private suspend fun drainCodec(
        decoder: MediaCodec,
        extractor: MediaExtractor,
        containerChannels: Int,
        sink: DecodingSink,
    ) {
        val info = MediaCodec.BufferInfo()
        var pcmEncoding = PcmFormat.ENCODING_16BIT
        var channels = containerChannels
        var inputEos = false
        var outputEos = false
        while (!outputEos) {
            coroutineContext.ensureActive()
            if (!inputEos) {
                while (true) {
                    val inIndex = decoder.dequeueInputBuffer(INPUT_POLL_TIMEOUT_US)
                    if (inIndex < 0) break
                    if (extractor.sampleSize < 0) {
                        decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEos = true
                        break
                    }
                    val inputBuffer = decoder.getInputBuffer(inIndex)!!
                    val size = extractor.readSampleData(inputBuffer, 0)
                    decoder.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
            while (true) {
                val outIndex = decoder.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // 规格以解码器为准，SBR 会抬高采样率
                    val outputFormat = decoder.outputFormat
                    pcmEncoding = PcmFormat.encodingOf(outputFormat)
                    outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)
                        .takeIf { it > 0 }?.let { sink.onSampleRateChanged(it) }
                    outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)
                        .takeIf { it > 0 }?.let { channels = it }
                    continue
                }
                if (outIndex < 0) break
                val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                if (!isConfig && info.size > 0) {
                    decoder.getOutputBuffer(outIndex)?.let { buffer ->
                        sink.accept(buffer, info.offset, info.size, channels, pcmEncoding)
                    }
                }
                decoder.releaseOutputBuffer(outIndex, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    outputEos = true
                    break
                }
            }
        }
    }

    // 进程内解码循环：每帧自带全部参数，逐帧解码无需跨帧状态
    private suspend fun drainInProcess(
        extractor: MediaExtractor,
        decoder: InProcessDecoder,
        sampleRate: Int,
        sink: DecodingSink,
    ) {
        sink.onSampleRateChanged(sampleRate)
        decoder.use {
            val pcm = FramePcm()
            var frame = ByteArray(INITIAL_FRAME_BYTES)
            while (true) {
                coroutineContext.ensureActive()
                val sampleSize = extractor.sampleSize.toInt()
                if (sampleSize < 0) break
                if (sampleSize > frame.size) frame = ByteArray(sampleSize)
                if (extractor.readSampleData(ByteBuffer.wrap(frame), 0) < 0) break
                // 坏帧跳过而不是整首分析失败：单帧静音对响度积分影响可忽略
                it.decodeSkippingCorrupt(frame, sampleSize)
                val decoded = pcm.encode(it)
                sink.accept(decoded, 0, decoded.limit(), it.channelCount, PcmFormat.ENCODING_FLOAT)
                extractor.advance()
            }
        }
    }

    /**
     * 解码输出到响度计的投递口。
     * 首块输出时才按采样率建表，之后不再改。
     */
    private class DecodingSink(initialSampleRate: Int) {

        private var sampleRate = initialSampleRate
        private var meter: LoudnessMeter? = null
        private var samples = FloatArray(0)

        fun onSampleRateChanged(rate: Int) {
            if (meter == null) sampleRate = rate
        }

        fun accept(buffer: ByteBuffer, offset: Int, size: Int, channels: Int, encoding: Int) {
            val bytesPerSample = PcmFormat.bytesPerSample(encoding)
            val bytesPerFrame = bytesPerSample * channels
            if (bytesPerFrame <= 0) return
            val frames = size / bytesPerFrame
            if (frames <= 0) return
            if (samples.size < frames * channels) samples = FloatArray(frames * channels)
            var cursor = offset
            var index = 0
            for (frame in 0 until frames) {
                for (channel in 0 until channels) {
                    samples[index++] = PcmFormat.read(buffer, cursor, encoding)
                    cursor += bytesPerSample
                }
            }
            val active = meter ?: LoudnessMeter(sampleRate.coerceAtLeast(1), channels).also { meter = it }
            active.accept(samples, frames)
        }

        fun result(): ReplayGainMeasurement? = meter?.result()
    }
}
