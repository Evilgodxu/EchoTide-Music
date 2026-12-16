package com.yichao.evilgodxu.data.music.playback.container.mkv

import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget

/** Cues 中的原始条目：时间为 TimestampScale 单位，Cluster 位置相对 Segment 内容起点 */
internal class MkvRawCue(
    val timecode: Long,
    val trackNumber: Long,
    val clusterPosition: Long,
)

/** Cues 元素解析：按 CueTrackPositions 逐条收集时间与 Cluster 相对位置 */
internal object MkvCues {

    fun parse(data: ByteArray, start: Int, end: Int): List<MkvRawCue> {
        val result = mutableListOf<MkvRawCue>()
        val cursor = EbmlCursor(data, start, end)
        while (cursor.position < end) {
            val header = cursor.readHeader()
            if (header.id == MkvId.CUE_POINT) parseCuePoint(data, header, result)
            cursor.position = header.contentEnd
        }
        return result
    }

    private fun parseCuePoint(data: ByteArray, header: EbmlByteHeader, out: MutableList<MkvRawCue>) {
        var cueTime: Long? = null
        val positions = mutableListOf<Pair<Long, Long>>()
        val cursor = EbmlCursor(data, header.contentStart, header.contentEnd)
        while (cursor.position < header.contentEnd) {
            val child = cursor.readHeader()
            when (child.id) {
                MkvId.CUE_TIME -> cueTime = cursor.readUInt(child)
                MkvId.CUE_TRACK_POSITIONS -> parseCueTrackPositions(data, child)?.let { positions += it }
            }
            cursor.position = child.contentEnd
        }
        val time = cueTime ?: return
        positions.forEach { (track, cluster) -> out += MkvRawCue(time, track, cluster) }
    }

    private fun parseCueTrackPositions(data: ByteArray, header: EbmlByteHeader): Pair<Long, Long>? {
        var trackNumber = -1L
        var clusterPosition = -1L
        val cursor = EbmlCursor(data, header.contentStart, header.contentEnd)
        while (cursor.position < header.contentEnd) {
            val child = cursor.readHeader()
            when (child.id) {
                MkvId.CUE_TRACK -> trackNumber = cursor.readUInt(child)
                MkvId.CUE_CLUSTER_POSITION -> if (clusterPosition < 0L) clusterPosition = cursor.readUInt(child)
            }
            cursor.position = child.contentEnd
        }
        if (trackNumber < 0L || clusterPosition < 0L) return null
        return trackNumber to clusterPosition
    }
}

/**
 * 基于 Cues 的定位索引：语义对齐 Media3 MatroskaSeekMap / ChunkIndex。
 * - Cue 按时间稳定排序；时间戳大于等于总时长的尾部落点被丢弃（至少保留首个）；
 * - 目标落在两个 Cue 之间时落到前一个 Cue（Cluster 起点），目标早于首个 Cue 时落到首个 Cue。
 */
internal class MkvSeekIndex(
    cueTimesUs: LongArray,
    cueClusterOffsets: LongArray,
    private val durationUs: Long,
) : SeekIndex {

    private val timesUs: LongArray
    private val offsets: LongArray

    init {
        require(cueTimesUs.size == cueClusterOffsets.size) { "Cue 时间与位置数量不一致" }
        require(cueTimesUs.isNotEmpty()) { "MkvSeekIndex 至少需要一个 Cue" }
        var count = cueTimesUs.size
        while (count > 1 && cueTimesUs[count - 1] >= durationUs) count--
        timesUs = cueTimesUs.copyOf(count)
        offsets = cueClusterOffsets.copyOf(count)
    }

    override val isSeekable: Boolean = true

    override fun resolve(timeUs: Long): SeekTarget {
        val clampedUs = timeUs.coerceIn(0L, maxOf(durationUs, 0L))
        var low = 0
        var high = timesUs.size - 1
        var index = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (timesUs[mid] <= clampedUs) {
                index = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return SeekTarget(
            timeUs = timesUs[index],
            byteOffset = offsets[index],
            exact = timesUs[index] == clampedUs,
        )
    }
}