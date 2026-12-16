package com.yichao.evilgodxu.data.music.playback.container.aac

import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget

/**
 * 裸 ADTS 流没有显式索引：用起始连续若干帧的平均帧长折算码率，
 * 以恒定码率估算总时长并按平均帧长对齐定位，定位后由解复用器重同步到真实帧边界。
 */
internal class AdtsSeekIndex(
    private val firstFrameOffset: Long,
    inputEndOffset: Long,
    private val bitrate: Int,
    private val frameSize: Int,
) : SeekIndex {

    private val dataSize: Long = (inputEndOffset - firstFrameOffset).coerceAtLeast(0L)

    val durationUs: Long = timeUsAt(inputEndOffset)

    override val isSeekable: Boolean = dataSize > 0L && bitrate > 0 && frameSize > 0

    override val isEstimated: Boolean = true

    fun timeUsAt(byteOffset: Long): Long {
        val delta = (byteOffset - firstFrameOffset).coerceAtLeast(0L)
        return delta * BITS_PER_BYTE * MICROS_PER_SECOND / bitrate
    }

    override fun resolve(timeUs: Long): SeekTarget {
        val clampedUs = timeUs.coerceIn(0L, durationUs)
        val rawOffset = clampedUs * bitrate / (MICROS_PER_SECOND * BITS_PER_BYTE)
        val alignedOffset = ((rawOffset / frameSize) * frameSize)
            .coerceAtMost(maxOf(0L, dataSize - frameSize))
            .coerceAtLeast(0L)
        val byteOffset = firstFrameOffset + alignedOffset
        val landedUs = timeUsAt(byteOffset)
        return SeekTarget(
            timeUs = landedUs,
            byteOffset = byteOffset,
            exact = landedUs == clampedUs,
        )
    }

    private companion object {
        const val BITS_PER_BYTE = 8L
        const val MICROS_PER_SECOND = 1_000_000L
    }
}
