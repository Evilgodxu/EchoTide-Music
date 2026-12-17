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
 * 整曲解码后交给 LoudnessMeter 统计。
 * 解码与解码核选择在 PcmDecode 里，与频谱分析共用同一条链。
 * 无有效音频时返回 null。
 */
@SuppressLint("UnsafeOptInUsageError")
internal object ReplayGainAnalyzer {

    suspend fun analyze(track: MusicTrack): ReplayGainMeasurement? = withContext(Dispatchers.IO) {
        // 只接受文件路径，URI 由调用方拦
        if (track.path.isBlank()) return@withContext null
        val extractor = MediaExtractor()
        try {
            // 平台没有 AIFF 提取器：直接走自实现容器解码，时长与参数由解码侧报上来
            if (PcmDecode.isAiffFile(track.path) || PcmDecode.isApeFile(track.path)) {
                val sink = DecodingSink(initialSampleRate = 0, channelMask = 0)
                return@withContext if (PcmDecode.drainStandalone(track.path, sink)) sink.result() else null
            }
            extractor.setDataSource(track.path)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                    .orEmpty().startsWith("audio/")
            }
            val mediaFormat = trackIndex?.let { extractor.getTrackFormat(it) }
            val sink = DecodingSink(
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
        private var meter: LoudnessMeter? = null
        private var samples = FloatArray(0)

        override fun onSampleRate(rate: Int) {
            // 表已建好就不再跟随，否则积分会中断
            if (meter == null) sampleRate = rate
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
            if (samples.size < frames * channels) samples = FloatArray(frames * channels)
            var cursor = offset
            var index = 0
            for (frame in 0 until frames) {
                for (channel in 0 until channels) {
                    samples[index++] = PcmFormat.read(buffer, cursor, encoding)
                    cursor += bytesPerSample
                }
            }
            val active = meter ?: LoudnessMeter(
                sampleRate = sampleRate.coerceAtLeast(1),
                channels = channels,
                channelWeights = LoudnessChannels.weights(channels, channelMask),
            ).also { meter = it }
            active.accept(samples, frames)
        }

        fun result(): ReplayGainMeasurement? = meter?.result()
    }
}
