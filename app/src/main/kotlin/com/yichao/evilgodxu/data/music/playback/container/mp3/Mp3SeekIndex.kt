package com.yichao.evilgodxu.data.music.playback.container.mp3

import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import kotlin.math.roundToLong

/** MP3 索引的统一补充：时长、媒体尾部与字节位置到时间的映射，供定位基准续推 */
internal interface Mp3SeekIndex : SeekIndex {
    val durationUs: Long?

    val dataEndOffset: Long?

    fun timeUsAt(byteOffset: Long): Long
}

/** 无索引信息时的回退：只保留起始位置与容器给出的时长 */
internal class Mp3UnseekableSeekIndex(
    private val startOffset: Long,
    override val durationUs: Long?,
) : Mp3SeekIndex {
    override val isSeekable: Boolean = false
    override val dataEndOffset: Long? = null

    override fun timeUsAt(byteOffset: Long): Long = 0L

    override fun resolve(timeUs: Long): SeekTarget = SeekTarget(
        timeUs = 0L,
        byteOffset = startOffset,
        exact = timeUs == 0L,
    )
}

/** 恒定码率估算：按码率与帧长把时间折算到对齐帧起点 */
internal class Mp3ConstantBitrateSeekIndex(
    private val firstFrameOffset: Long,
    private val inputEndOffset: Long,
    private val bitrate: Int,
    private val frameSize: Int,
    private val explicitDurationUs: Long? = null,
) : Mp3SeekIndex {

    override val isSeekable: Boolean = true
    override val dataEndOffset: Long = inputEndOffset
    override val durationUs: Long = explicitDurationUs ?: timeUsAt(inputEndOffset)

    override fun timeUsAt(byteOffset: Long): Long {
        val delta = (byteOffset - firstFrameOffset).coerceAtLeast(0L)
        return delta * BITS_PER_BYTE * MICROS_PER_SECOND / bitrate
    }

    override fun resolve(timeUs: Long): SeekTarget {
        val duration = durationUs
        if (explicitDurationUs != null && timeUs >= duration) {
            val finalFrameOffset = maxOf(firstFrameOffset, inputEndOffset - frameSize)
            val frameDurationUs = timeUsAt(firstFrameOffset + frameSize)
            return SeekTarget(
                timeUs = maxOf(0L, duration - frameDurationUs),
                byteOffset = finalFrameOffset,
                exact = false,
            )
        }
        val clampedUs = timeUs.coerceIn(0L, duration)
        val maxScaledTimeUs = Long.MAX_VALUE / bitrate
        val positionOffset = (clampedUs.coerceAtMost(maxScaledTimeUs) * bitrate) /
            (MICROS_PER_SECOND * BITS_PER_BYTE)
        var alignedOffset = (positionOffset / frameSize) * frameSize
        val dataSize = (inputEndOffset - firstFrameOffset).coerceAtLeast(0L)
        alignedOffset = minOf(alignedOffset, dataSize - frameSize).coerceAtLeast(0L)
        val frameOffset = firstFrameOffset + alignedOffset
        val landedUs = timeUsAt(frameOffset)
        return SeekTarget(
            timeUs = landedUs,
            byteOffset = frameOffset,
            exact = landedUs == clampedUs,
        )
    }

    private companion object {
        const val BITS_PER_BYTE = 8L
        const val MICROS_PER_SECOND = 1_000_000L
    }
}

/** Xing/Info 帧的 TOC 索引：按百分比线性插值出目标字节位置 */
internal class Mp3XingSeekIndex(
    private val xingFrameOffset: Long,
    private val xingFrameSize: Int,
    private val dataSize: Long,
    override val durationUs: Long,
    private val tableOfContents: LongArray,
) : Mp3SeekIndex {

    override val isSeekable: Boolean = true
    override val dataEndOffset: Long = xingFrameOffset + dataSize

    override fun timeUsAt(byteOffset: Long): Long {
        val offset = byteOffset - xingFrameOffset
        if (offset <= xingFrameSize) return 0L
        val scaledPosition = offset.toDouble() * TOC_SCALE / dataSize
        val tableIndex = floorIndex(tableOfContents, scaledPosition.toLong())
        val previousScaled = tableOfContents[tableIndex]
        val nextScaled = if (tableIndex == LAST_TOC_INDEX) {
            TOC_SCALE_LONG
        } else {
            tableOfContents[tableIndex + 1]
        }
        val previousTimeUs = durationUs * tableIndex / TOC_ENTRY_COUNT
        val nextTimeUs = durationUs * (tableIndex + 1) / TOC_ENTRY_COUNT
        val fraction = if (previousScaled == nextScaled) {
            0.0
        } else {
            (scaledPosition - previousScaled) / (nextScaled - previousScaled)
        }
        val interpolated = previousTimeUs + (fraction * (nextTimeUs - previousTimeUs)).roundToLong()
        return interpolated.coerceIn(0L, durationUs)
    }

    override fun resolve(timeUs: Long): SeekTarget {
        val clampedUs = timeUs.coerceIn(0L, durationUs)
        val percent = clampedUs.toDouble() * TOC_ENTRY_COUNT / durationUs
        val scaledPosition = when {
            percent <= 0.0 -> 0.0
            percent >= TOC_ENTRY_COUNT.toDouble() -> TOC_SCALE
            else -> {
                val previousIndex = percent.toInt()
                val previousScaled = tableOfContents[previousIndex].toDouble()
                val nextScaled = if (previousIndex == LAST_TOC_INDEX) {
                    TOC_SCALE
                } else {
                    tableOfContents[previousIndex + 1].toDouble()
                }
                previousScaled + (percent - previousIndex) * (nextScaled - previousScaled)
            }
        }
        val rawOffset = (scaledPosition / TOC_SCALE * dataSize).roundToLong()
        val offset = rawOffset.coerceIn(xingFrameSize.toLong(), dataSize - 1L)
        val byteOffset = xingFrameOffset + offset
        val landedUs = timeUsAt(byteOffset)
        return SeekTarget(
            timeUs = landedUs,
            byteOffset = byteOffset,
            exact = landedUs == clampedUs,
        )
    }

    private companion object {
        const val TOC_ENTRY_COUNT = 100
        const val LAST_TOC_INDEX = 99
        const val TOC_SCALE = 256.0
        const val TOC_SCALE_LONG = 256L
    }
}

/** VBRI 帧的显式时间/位置表索引 */
internal class Mp3VbriSeekIndex(
    private val timesUs: LongArray,
    private val positions: LongArray,
    override val durationUs: Long,
    private val dataStartOffset: Long,
    override val dataEndOffset: Long,
) : Mp3SeekIndex {

    override val isSeekable: Boolean = true

    override fun resolve(timeUs: Long): SeekTarget {
        val clampedUs = timeUs.coerceIn(0L, durationUs)
        val index = floorIndex(timesUs, clampedUs)
        val landedUs = timesUs[index]
        return SeekTarget(
            timeUs = landedUs,
            byteOffset = positions[index],
            exact = landedUs == clampedUs,
        )
    }

    override fun timeUsAt(byteOffset: Long): Long {
        if (positions.isEmpty()) return 0L
        val target = maxOf(byteOffset, dataStartOffset)
        return timesUs[floorIndex(positions, target)]
    }
}

/** 返回不超过 [target] 的最后一个下标；目标小于首项时回落到 0 */
private fun floorIndex(values: LongArray, target: Long): Int {
    var low = 0
    var high = values.lastIndex
    var found = 0
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (values[mid] <= target) {
            found = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return found
}
