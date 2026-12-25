package com.yichao.evilgodxu.data.music.playback.automix

import com.yichao.evilgodxu.data.music.playback.pcm.PcmTrimmer
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.core.TimelineEntry
import com.yichao.evilgodxu.data.music.playback.core.TrackOpener
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * 解码曲目某一段区间为分析用单声道 PCM 与侧信号：独立 open/close，与正在播放的主解码器互不共享缓冲。
 * 播放侧预分析与曲库批量预分析共用同一入口，保证同一边界窗口得出同一份画像。
 */
internal object MixSegmentDecoder {
    const val TAIL_WINDOW_US = 45_000_000L
    const val HEAD_WINDOW_US = 48_000_000L

    private const val MIN_PCM_SCRATCH_BYTES = 4 * 1024 * 1024

    class SegmentPcm(
        val mono: FloatArray,
        val side: FloatArray?,
        val sampleRate: Int,
        val channelCount: Int,
        val startUs: Long,
        val trackDurationUs: Long,
    )

    suspend fun decode(
        opener: TrackOpener,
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
            return SegmentPcm(mono.copyOf(filled), side?.copyOf(filled), sr, channels, startUs, trackDurationUs)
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
}