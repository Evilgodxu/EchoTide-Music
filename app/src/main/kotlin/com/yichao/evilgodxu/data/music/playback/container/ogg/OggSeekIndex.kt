package com.yichao.evilgodxu.data.music.playback.container.ogg

import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget

/**
 * Ogg 页级定位索引。
 *
 * Ogg 的 granule position 是页内最后一个完成包的结束样本号，且末页可能带尾部裁剪；
 * 索引以页边界为候选点并返回落页的起始样本（前一音频页的 granule，首页为 0），
 * 不按码率估算。定位后由解复用器在页内跳过目标之前的包并重设时间基准。
 */
internal class OggSeekIndex(
    private val source: RandomAccessSource,
    private val serialNumber: Long,
    private val firstAudioPageOffset: Long,
    private val sampleRate: Int,
    val durationGranules: Long,
) : SeekIndex {

    val durationUs: Long = AudioTime.samplesToDurationUs(durationGranules, sampleRate)

    override val isSeekable: Boolean =
        durationGranules > 0L && source.size > firstAudioPageOffset

    private val probe = OggPageReader(source)

    internal data class Resolution(
        val target: SeekTarget,
        val startGranule: Long,
    )

    override fun resolve(timeUs: Long): SeekTarget = resolveDetail(timeUs).target

    internal fun resolveDetail(timeUs: Long): Resolution {
        val clampedUs = timeUs.coerceIn(0L, durationUs)
        if (!isSeekable) {
            return Resolution(
                target = SeekTarget(
                    timeUs = 0L,
                    byteOffset = firstAudioPageOffset,
                    exact = clampedUs == 0L,
                ),
                startGranule = 0L,
            )
        }
        if (clampedUs == 0L) {
            return Resolution(
                target = SeekTarget(timeUs = 0L, byteOffset = firstAudioPageOffset, exact = true),
                startGranule = 0L,
            )
        }
        if (clampedUs >= durationUs) {
            return Resolution(
                target = SeekTarget(
                    timeUs = durationUs,
                    byteOffset = source.size,
                    exact = true,
                ),
                startGranule = durationGranules,
            )
        }
        val targetGranule = granuleAtTime(clampedUs)
        val pageOffset = firstPageAfterGranule(targetGranule)
        if (pageOffset < 0L) {
            return Resolution(
                target = SeekTarget(
                    timeUs = durationUs,
                    byteOffset = source.size,
                    exact = true,
                ),
                startGranule = durationGranules,
            )
        }
        val landingOffset = walkBackToPacketStart(pageOffset)
        val startGranule = previousGranule(landingOffset)
        val landedUs = AudioTime.samplesToDurationUs(startGranule, sampleRate)
        return Resolution(
            target = SeekTarget(
                timeUs = landedUs,
                byteOffset = landingOffset,
                exact = landedUs == clampedUs,
            ),
            startGranule = startGranule,
        )
    }

    private fun granuleAtTime(timeUs: Long): Long {
        val maxScaledTimeUs = Long.MAX_VALUE / sampleRate
        return (timeUs.coerceAtMost(maxScaledTimeUs) * sampleRate) / AudioTime.MICROS_PER_SECOND
    }

    /** 二分查找首个 granule 大于目标的音频页 */
    private fun firstPageAfterGranule(targetGranule: Long): Long {
        var low = firstAudioPageOffset
        var high = source.size
        var upper = -1L
        while (low < high) {
            val mid = low + (high - low) / 2
            if (!probe.findNextPage(mid, high, serialNumber)) {
                high = mid
                continue
            }
            val pageOffset = probe.header.offset
            if (probe.header.granulePosition > targetGranule) {
                upper = pageOffset
                high = pageOffset
            } else {
                low = probe.header.pageEnd
            }
        }
        return upper
    }

    /** 若落页以续包开头，则回到该续包起始页，保证落点位于包边界 */
    private fun walkBackToPacketStart(pageOffset: Long): Long {
        var landing = pageOffset
        while (true) {
            if (!probe.loadPageAt(landing) || !probe.header.isContinued) return landing
            if (!probe.findPreviousPage(landing, firstAudioPageOffset, serialNumber)) return landing
            val previous = probe.header.offset
            if (previous >= landing) return landing
            landing = previous
        }
    }

    private fun previousGranule(pageOffset: Long): Long {
        if (pageOffset <= firstAudioPageOffset) return 0L
        var bound = pageOffset
        while (bound > firstAudioPageOffset) {
            if (!probe.findPreviousPage(bound, firstAudioPageOffset, serialNumber)) return 0L
            val previous = probe.header.offset
            if (probe.header.granulePosition >= 0L) return probe.header.granulePosition
            if (previous >= bound) return 0L
            bound = previous
        }
        return 0L
    }
}

/** 读取逻辑流末个有效页的 granule；忽略尾部截断页与 granule 未定义的页 */
internal fun findLastOggGranule(
    source: RandomAccessSource,
    serialNumber: Long,
    firstAudioPageOffset: Long,
): Long? {
    val probe = OggPageReader(source)
    var bound = source.size
    while (bound > firstAudioPageOffset) {
        if (!probe.findPreviousPage(bound, firstAudioPageOffset, serialNumber)) return null
        val pageOffset = probe.header.offset
        if (probe.header.granulePosition >= 0L) return probe.header.granulePosition
        if (pageOffset >= bound) return null
        bound = pageOffset
    }
    return null
}
