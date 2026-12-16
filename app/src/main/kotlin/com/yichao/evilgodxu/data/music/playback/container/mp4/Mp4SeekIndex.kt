package com.yichao.evilgodxu.data.music.playback.container.mp4

import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget

/** 样本级定位解析结果：目标样本下标与对外定位点 */
internal data class Mp4SampleResolution(
    val sampleIndex: Int,
    val target: SeekTarget,
)

/** 可映射回样本表的定位索引，MP4 样本表解复用器据此续读 */
internal interface Mp4SampleSeekIndex : SeekIndex {
    fun resolveSample(timeUs: Long): Mp4SampleResolution
}

/**
 * 基于 MP4 样本表的定位索引：优先取不晚于目标时间的同步样本，
 * 目标早于首个同步样本时落到其后首个同步样本；返回该样本的起始时间与字节偏移。
 */
internal class Mp4SeekIndex(
    private val table: Mp4SampleTable,
    private val durationUs: Long,
) : Mp4SampleSeekIndex {

    override val isSeekable: Boolean = table.sampleCount > 0

    override fun resolve(timeUs: Long): SeekTarget = resolveSample(timeUs).target

    override fun resolveSample(timeUs: Long): Mp4SampleResolution {
        val clampedUs = timeUs.coerceIn(0L, durationUs)
        val sampleIndex = findSynchronizationSample(clampedUs)
        val landedUs = table.timestampsUs[sampleIndex]
        val target = SeekTarget(
            timeUs = landedUs,
            byteOffset = table.offsets[sampleIndex],
            exact = landedUs == clampedUs,
        )
        return Mp4SampleResolution(sampleIndex, target)
    }

    private fun findSynchronizationSample(timeUs: Long): Int {
        if (table.hasOnlySyncSamples) {
            val index = floorTimestampIndex(timeUs)
            return if (index < 0) 0 else index
        }
        val syncIndices = table.syncSampleIndices
        if (syncIndices.isEmpty()) return 0
        var low = 0
        var high = syncIndices.size - 1
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val sampleIndex = syncIndices[mid]
            if (table.timestampsUs[sampleIndex] <= timeUs) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return if (found < 0) syncIndices[0] else syncIndices[found]
    }

    private fun floorTimestampIndex(timeUs: Long): Int {
        var low = 0
        var high = table.sampleCount - 1
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (table.timestampsUs[mid] <= timeUs) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return found
    }
}
