package com.yichao.evilgodxu.data.music.playback.automix

import com.yichao.evilgodxu.data.music.playback.PcmTrimmer
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.core.TimelineEntry
import com.yichao.evilgodxu.data.music.playback.core.TrackOpener
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * 在独立 IO 调度器上解码 A 尾段与 B 头段做声学画像和 B 增益预解析，绝不占用播放泵线程。
 * 解码器单独 open/close，与正在播放的主解码器互不共享缓冲或 demuxer。
 */
internal class BackgroundAutoMixAnalyzer(
    private val opener: TrackOpener,
    private val previewGain: suspend (TimelineEntry) -> Float,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) : AutoMixAnalyzer {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val lock = Any()
    private val cache = LinkedHashMap<Pair<String, String>, AutoMixPairAnalysis>(4, 0.75f, true)
    private var job: Job? = null
    private var requestedKey: Pair<String, String>? = null
    private var closed = false

    override fun request(a: TimelineEntry, b: TimelineEntry, durationAUs: Long, enabled: Boolean) {
        if (durationAUs <= 0L && enabled) return
        synchronized(lock) {
            if (closed) return
            if (!enabled) {
                job?.cancel()
                job = null
                requestedKey = null
                return
            }
            val key = a.entryKey to b.entryKey
            if (cache.containsKey(key)) return
            if (requestedKey == key && job?.isActive == true) return
            job?.cancel()
            requestedKey = key
            job = scope.launch { analyzePair(key, a, b, durationAUs) }
        }
    }

    override fun peek(a: TimelineEntry, b: TimelineEntry): AutoMixPairAnalysis? =
        synchronized(lock) { cache[a.entryKey to b.entryKey] }

    override fun close() {
        synchronized(lock) {
            closed = true
            job?.cancel()
            job = null
            cache.clear()
        }
        scope.cancel()
    }

    private suspend fun analyzePair(
        key: Pair<String, String>,
        a: TimelineEntry,
        b: TimelineEntry,
        durationAUs: Long,
    ) {
        try {
            val aSeekUs = (durationAUs - TAIL_WINDOW_US).coerceAtLeast(0L)
            val tail = decodeSegment(a, aSeekUs, TAIL_WINDOW_US) ?: return
            val head = decodeSegment(b, 0L, HEAD_WINDOW_US) ?: return
            currentCoroutineContext().ensureActive()
            val durationBUs = head.trackDurationUs.takeIf { it > 0L } ?: return
            val gainB = try {
                previewGain(b)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                1f
            }.takeIf { it.isFinite() && it > 0f } ?: 1f
            val tailFeatures = AutoMixSegmentAnalyzer.analyze(tail.mono, tail.sampleRate, tail.startUs, tail.side)
            val headFeatures = AutoMixSegmentAnalyzer.analyze(head.mono, head.sampleRate, head.startUs, head.side)
            val analysis = AutoMixPairAnalysis(tailFeatures, headFeatures, durationBUs, gainB)
            synchronized(lock) {
                if (closed) return
                cache[key] = analysis
                while (cache.size > MAX_CACHE_ENTRIES) {
                    val eldest = cache.keys.first()
                    cache.remove(eldest)
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            // 预分析失败只意味着这一对不做自动过渡，自然接续照常可用
        }
    }

    private suspend fun decodeSegment(
        entry: TimelineEntry,
        segmentStartUs: Long,
        windowUs: Long,
    ): SegmentPcm? {
        val track = try {
            opener.open(entry)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        } ?: return null
        try {
            val sr = track.decoder.outputSampleRate
            val channels = track.decoder.channelCount
            if (sr <= 0 || channels !in 1..8) return null
            val info = track.demuxer.info
            val trackDurationUs = info.durationUs ?: 0L
            track.demuxer.seek(segmentStartUs.coerceAtLeast(0L))
            track.reopenDecoder()
            val bytesPerFrame = PcmEncoding.FLOAT.bytesPerSample * channels
            val trimmer = PcmTrimmer(
                bytesPerFrame,
                info.encoderDelaySamples,
                info.encoderPaddingSamples,
            )
            val packetBuffer = PacketBuffer(ByteBuffer.allocate(track.packetCapacity))
            var pcmScratch = ByteBuffer.allocateDirect(
                maxOf(MIN_PCM_SCRATCH_BYTES.toLong(), track.packetCapacity.toLong() * channels * 4L)
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt(),
            )
            var packetBytes = ByteArray(track.packetCapacity.coerceAtLeast(64 * 1024))
            val mono = FloatArray((windowUs * sr / 1_000_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            // 立体声额外保留侧信号 (L-R)/2：人声多居中而前奏声部较宽，侧/中比可区分前奏与人声
            val side = if (channels == 2) FloatArray(mono.size) else null
            var filled = 0
            var skipUntilUs: Long? = segmentStartUs.coerceAtLeast(0L)
            var actualStartUs: Long? = null

            while (filled < mono.size) {
                currentCoroutineContext().ensureActive()
                when (track.demuxer.read(packetBuffer)) {
                    DemuxRead.Packet -> {
                        val endUs = packetBuffer.timeUs + packetBuffer.durationUs
                        val skipTarget = skipUntilUs
                        if (skipTarget != null && endUs <= skipTarget) continue
                        skipUntilUs = null
                        val payload = packetBuffer.payload
                        val packetSize = payload.remaining()
                        if (packetSize <= 0) continue
                        if (packetBytes.size < packetSize) packetBytes = ByteArray(packetSize)
                        payload.get(packetBytes, 0, packetSize)
                        track.decoder.decode(packetBytes, packetSize)
                        val byteCount = track.decoder.frameByteCount(PcmEncoding.FLOAT)
                        if (byteCount <= 0) continue
                        if (pcmScratch.capacity() < byteCount) pcmScratch = ByteBuffer.allocateDirect(byteCount)
                        pcmScratch.clear()
                        pcmScratch.limit(pcmScratch.capacity())
                        val written = track.decoder.writePcm(pcmScratch, PcmEncoding.FLOAT)
                        if (written <= 0) continue
                        pcmScratch.position(0)
                        pcmScratch.limit(written)
                        val trimmed = trimmer.trim(pcmScratch)
                        if (!trimmed.hasRemaining()) continue
                        if (actualStartUs == null) {
                            actualStartUs = packetBuffer.timeUs.coerceAtLeast(0L)
                        }
                        val frames = trimmed.remaining() / bytesPerFrame
                        val take = minOf(frames, (mono.size - filled) / channels)
                        var offset = trimmed.position()
                        for (f in 0 until take) {
                            var sum = 0.0
                            for (ch in 0 until channels) {
                                val idx = offset + ch * 4
                                val bits = (trimmed.get(idx).toInt() and 0xFF) or
                                    ((trimmed.get(idx + 1).toInt() and 0xFF) shl 8) or
                                    ((trimmed.get(idx + 2).toInt() and 0xFF) shl 16) or
                                    ((trimmed.get(idx + 3).toInt() and 0xFF) shl 24)
                                sum += java.lang.Float.intBitsToFloat(bits).toDouble()
                            }
                            if (side != null) {
                                val lBits = (trimmed.get(offset).toInt() and 0xFF) or
                                    ((trimmed.get(offset + 1).toInt() and 0xFF) shl 8) or
                                    ((trimmed.get(offset + 2).toInt() and 0xFF) shl 16) or
                                    ((trimmed.get(offset + 3).toInt() and 0xFF) shl 24)
                                val rBits = (trimmed.get(offset + 4).toInt() and 0xFF) or
                                    ((trimmed.get(offset + 5).toInt() and 0xFF) shl 8) or
                                    ((trimmed.get(offset + 6).toInt() and 0xFF) shl 16) or
                                    ((trimmed.get(offset + 7).toInt() and 0xFF) shl 24)
                                side[filled] = (java.lang.Float.intBitsToFloat(lBits) - java.lang.Float.intBitsToFloat(rBits)) * 0.5f
                            }
                            mono[filled++] = (sum / channels).toFloat()
                            offset += bytesPerFrame
                        }
                    }

                    DemuxRead.EndOfStream -> break
                }
            }
            if (filled < sr / 2) return null
            val startUs = actualStartUs ?: segmentStartUs.coerceAtLeast(0L)
            return SegmentPcm(mono.copyOf(filled), side?.copyOf(filled), sr, startUs, trackDurationUs)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            return null
        } finally {
            try {
                track.close()
            } catch (_: Throwable) {
            }
        }
    }

    private class SegmentPcm(
        val mono: FloatArray,
        val side: FloatArray?,
        val sampleRate: Int,
        val startUs: Long,
        val trackDurationUs: Long,
    )

    private companion object {
        const val TAIL_WINDOW_US = 45_000_000L
        const val HEAD_WINDOW_US = 48_000_000L
        const val MIN_PCM_SCRATCH_BYTES = 4 * 1024 * 1024
        const val MAX_CACHE_ENTRIES = 4
    }
}
