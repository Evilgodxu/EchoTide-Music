package com.yichao.evilgodxu.data.music.playback.container.amr

import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget

/**
 * AMR 没有显式索引：起始帧尺寸一致时按恒定码率估算总时长，
 * 以帧长对齐定位到不晚于目标时间的帧起点，语义对齐 Media3 `ConstantBitrateSeekMap`。
 */
internal class AmrSeekIndex(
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