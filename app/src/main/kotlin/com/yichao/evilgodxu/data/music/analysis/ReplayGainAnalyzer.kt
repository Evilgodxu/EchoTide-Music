package com.yichao.evilgodxu.data.music.analysis

import android.media.MediaExtractor
import android.media.MediaFormat
import com.yichao.evilgodxu.data.music.model.MusicTrack
import android.annotation.SuppressLint
import com.yichao.evilgodxu.log.CrashLogManager
import com.yichao.evilgodxu.utils.ignoreFailure
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 整曲解码后交给响度计量统计。
 * 解码与解码核选择在 PcmDecode 里，与频谱分析共用同一条链。
 * 计量默认走原生核直接读解码缓冲，原生不可用或缓冲非常规时退回 Kotlin 实现。
 * 无有效音频时返回 null。
 */
@SuppressLint("UnsafeOptInUsageError")
internal object ReplayGainAnalyzer {

    suspend fun analyze(track: MusicTrack): ReplayGainMeasurement? = withContext(Dispatchers.IO) {
        // 只接受文件路径，URI 由调用方拦
        if (track.path.isBlank()) return@withContext null
        val extractor = MediaExtractor()
        var activeSink: DecodingSink? = null
        fun newSink(initialSampleRate: Int, channelMask: Int): DecodingSink =
            DecodingSink(initialSampleRate, channelMask).also { activeSink = it }
        try {
            // 平台没有 AIFF 提取器：直接走自实现容器解码，时长与参数由解码侧报上来
            // 探测结果复用给解码侧，避免同一文件头读两遍
            val standalone = PcmDecode.probeStandalone(track.path)
            if (standalone != PcmDecode.StandaloneKind.NONE) {
                val sink = newSink(initialSampleRate = 0, channelMask = 0)
                return@withContext if (PcmDecode.drainStandalone(track.path, sink, standalone)) {
                    sink.result()
                } else {
                    null
                }
            }
            extractor.setDataSource(track.path)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                    .orEmpty().startsWith("audio/")
            }
            val mediaFormat = trackIndex?.let { extractor.getTrackFormat(it) }
            val sink = newSink(
                initialSampleRate = mediaFormat?.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0) ?: 0,
                channelMask = mediaFormat?.getInteger(MediaFormat.KEY_CHANNEL_MASK, 0) ?: 0,
            )
            if (mediaFormat == null) {
                // 容器认不出音轨时只有 Ogg FLAC 能自己解，其余按无有效音频处理
                return@withContext if (PcmDecode.drainStandalone(track.path, sink)) sink.result() else null
            }
            extractor.selectTrack(trackIndex)
            val mime = mediaFormat.getString(MediaFormat.KEY_MIME) ?: return@withContext null
            val sampleRate = mediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)
            val channels = mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)
            if (sampleRate <= 0 || channels <= 0) return@withContext null

            // 没有可用解码器（仅 ALAC 如此）就没法统计
            if (!PcmDecode.drain(extractor, mediaFormat, mime, track.path, sink)) {
                return@withContext null
            }
            sink.result()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLogManager.logException("ReplayGainAnalyzer", "响度分析失败: 歌曲=${track.title}", e)
            null
        } finally {
            activeSink?.release()
            ignoreFailure { extractor.release() }
        }
    }

    /**
     * 解码输出到响度计的投递口。
     * 首块输出时才按采样率建表，之后不再改。
     */
    private class DecodingSink(
        initialSampleRate: Int,
        private val channelMask: Int,
    ) : PcmTarget {

        private var sampleRate = initialSampleRate
        private var handle = 0L
        private var meter: LoudnessMeter? = null
        private var weights: DoubleArray? = null
        private var samples = FloatArray(0)

        override fun onSampleRate(rate: Int) {
            // 表已建好就不再跟随，否则积分会中断
            if (handle == 0L && meter == null) sampleRate = rate
        }

        override suspend fun accept(
            buffer: ByteBuffer,
            offset: Int,
            size: Int,
            channels: Int,
            encoding: Int,
        ) {
            // PCM 一律小端；平台与自建核给的直接缓冲视图未必是小端，读之前统一
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            val bytesPerSample = PcmFormat.bytesPerSample(encoding)
            val bytesPerFrame = bytesPerSample * channels
            if (bytesPerFrame <= 0) return
            val frames = size / bytesPerFrame
            if (frames <= 0) return
            ensureMeter(channels)
            val activeHandle = handle
            if (activeHandle != 0L &&
                NativeLoudness.acceptPcm(activeHandle, buffer, offset, frames, encoding)
            ) {
                return
            }
            if (activeHandle != 0L) {
                // 非直接缓冲等未能送入的情形：拆掉原生句柄，退回 Kotlin 计量
                NativeLoudness.destroy(activeHandle)
                handle = 0L
            }
            val active = meter ?: LoudnessMeter(
                sampleRate = sampleRate.coerceAtLeast(1),
                channels = channels,
                channelWeights = weights ?: LoudnessChannels.weights(channels, channelMask),
            ).also { meter = it }
            if (samples.size < frames * channels) samples = FloatArray(frames * channels)
            var cursor = offset
            var index = 0
            for (frame in 0 until frames) {
                for (channel in 0 until channels) {
                    samples[index++] = PcmFormat.read(buffer, cursor, encoding)
                    cursor += bytesPerSample
                }
            }
            active.accept(samples, frames)
        }

        private fun ensureMeter(channels: Int) {
            if (handle != 0L || meter != null) return
            val channelWeights = LoudnessChannels.weights(channels, channelMask)
            weights = channelWeights
            handle = NativeLoudness.create(sampleRate.coerceAtLeast(1), channels, channelWeights)
            if (handle == 0L) {
                meter = LoudnessMeter(sampleRate.coerceAtLeast(1), channels, channelWeights)
            }
        }

        fun result(): ReplayGainMeasurement? {
            val activeHandle = handle
            if (activeHandle != 0L) {
                val out = DoubleArray(3)
                return if (NativeLoudness.result(activeHandle, out)) {
                    ReplayGainMeasurement(out[0], out[1], out[2])
                } else {
                    null
                }
            }
            return meter?.result()
        }

        fun release() {
            if (handle != 0L) {
                NativeLoudness.destroy(handle)
                handle = 0L
            }
            meter = null
        }
    }
}