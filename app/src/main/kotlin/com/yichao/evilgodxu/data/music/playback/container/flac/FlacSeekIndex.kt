package com.yichao.evilgodxu.data.music.playback.container.flac

import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget

/** 从请求时间折算目标样本与钳制后的时间；总样本未知时只按采样率换算 */
private class FlacSeekProbe(
    val clampedUs: Long,
    val sampleNumber: Long,
)

private fun probeSeek(format: FlacStreamFormat, timeUs: Long): FlacSeekProbe {
    val durationUs = format.durationUs
    val clampedUs = if (durationUs != null) {
        timeUs.coerceIn(0L, durationUs)
    } else {
        timeUs.coerceAtLeast(0L)
    }
    val maxScaledTimeUs = Long.MAX_VALUE / format.sampleRate
    val scaledSample = (clampedUs.coerceAtMost(maxScaledTimeUs) * format.sampleRate) /
        AudioTime.MICROS_PER_SECOND
    val targetSample = if (format.totalSamples > 0L) {
        scaledSample.coerceIn(0L, format.totalSamples - 1L)
    } else {
        scaledSample
    }
    return FlacSeekProbe(clampedUs, targetSample)
}

/** 容器显式 SEEKTABLE：取样本号不大于目标样本的最近点，没有则回落到起始点 */
internal class FlacSeekTableIndex(
    private val firstFrameOffset: Long,
    private val sampleNumbers: LongArray,
    private val offsets: LongArray,
    private val format: FlacStreamFormat,
) : SeekIndex {

    override val isSeekable: Boolean = sampleNumbers.isNotEmpty()

    override fun resolve(timeUs: Long): SeekTarget {
        val probe = probeSeek(format, timeUs)
        if (sampleNumbers.isEmpty()) {
            return SeekTarget(0L, firstFrameOffset, exact = probe.clampedUs == 0L)
        }
        var low = 0
        var high = sampleNumbers.size - 1
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (sampleNumbers[mid] <= probe.sampleNumber) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        val pointSample: Long
        val pointOffset: Long
        if (found >= 0) {
            pointSample = sampleNumbers[found]
            pointOffset = offsets[found]
        } else {
            pointSample = 0L
            pointOffset = 0L
        }
        val landedUs = AudioTime.samplesToDurationUs(pointSample, format.sampleRate)
        return SeekTarget(
            timeUs = landedUs,
            byteOffset = firstFrameOffset + pointOffset,
            exact = landedUs == probe.clampedUs,
        )
    }
}

/**
 * 无 SEEKTABLE 时的帧定位：先按字节范围做对数步进二分，收窄到窗口内再顺序扫描帧头。
 * 找到的始终是样本号不大于目标样本的帧，调用方按落点时间向后丢弃样本即可对齐。
 */
internal class FlacFrameIndex(
    private val firstFrameOffset: Long,
    private val sourceSize: Long,
    private val format: FlacStreamFormat,
    private val scanner: FlacFrameScanner,
) : SeekIndex {

    override val isSeekable: Boolean = format.totalSamples > 0L

    private val probeHeader = FlacFrameHeader()
    private val minGap: Long = maxOf(
        format.minFrameSize,
        FlacFrameScanner.MIN_FRAME_HEADER_BYTES,
    ).toLong()

    override fun resolve(timeUs: Long): SeekTarget {
        val durationUs = format.durationUs
            ?: return SeekTarget(0L, firstFrameOffset, exact = timeUs <= 0L)
        val clampedUs = timeUs.coerceIn(0L, durationUs)
        val maxScaledTimeUs = Long.MAX_VALUE / format.sampleRate
        val targetSample = ((clampedUs.coerceAtMost(maxScaledTimeUs) * format.sampleRate) /
            AudioTime.MICROS_PER_SECOND).coerceIn(0L, format.totalSamples - 1L)
        val header = probeHeader
        if (!scanner.readHeaderAt(firstFrameOffset, header)) {
            throw DemuxException.MalformedContainer("FLAC 首帧帧头无效，无法建立帧索引")
        }
        var bestOffset = firstFrameOffset
        var bestSample = header.firstSampleNumber
        var highOffset = sourceSize
        while (highOffset - bestOffset > SEQUENTIAL_WINDOW_BYTES) {
            val mid = bestOffset + (highOffset - bestOffset) / 2
            if (mid <= bestOffset) break
            val found = scanner.findNext(mid, highOffset, header)
            if (found >= 0L) {
                if (header.firstSampleNumber <= targetSample) {
                    bestOffset = found
                    bestSample = header.firstSampleNumber
                } else {
                    highOffset = found
                }
            } else {
                highOffset = mid
            }
        }
        while (true) {
            val from = bestOffset + minGap
            if (from >= highOffset) break
            val found = scanner.findNext(from, highOffset, header)
            if (found < 0L) break
            if (header.firstSampleNumber > targetSample) break
            bestOffset = found
            bestSample = header.firstSampleNumber
        }
        val landedUs = AudioTime.samplesToDurationUs(bestSample, format.sampleRate)
        return SeekTarget(
            timeUs = landedUs,
            byteOffset = bestOffset,
            exact = landedUs == clampedUs,
        )
    }

    private companion object {
        const val SEQUENTIAL_WINDOW_BYTES = 64L * 1024
    }
}
