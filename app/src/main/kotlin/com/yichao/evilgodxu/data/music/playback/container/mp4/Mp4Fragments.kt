package com.yichao.evilgodxu.data.music.playback.container.mp4

import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import com.yichao.evilgodxu.data.music.playback.container.readBytes

/** sidx 中一条引用的分片起点：呈现时间（微秒）与源内绝对字节偏移 */
internal data class Mp4SidxChunk(
    val timeUs: Long,
    val offset: Long,
)

internal class Mp4SidxIndex(
    val chunks: List<Mp4SidxChunk>,
    /** 全部引用累计结束时间；无引用时为 null */
    val endTimeUs: Long?,
)

/** 顺序扫描全部 moof，把目标音频轨的分片样本展开为统一样本表 */
internal class Mp4FragmentTable(
    val table: Mp4SampleTable,
    /** 每个 moof 的源内起始偏移与它在样本表中的首样本下标 */
    val moofStarts: LongArray,
    val moofFirstSampleIndices: IntArray,
)

internal object Mp4FragmentParser {

    private const val MAX_SAMPLE_COUNT = 32_000_000

    private class SampleArrays(capacity: Int = 64) {
        var count = 0
            private set
        private var offsets = LongArray(capacity)
        private var sizes = IntArray(capacity)
        private var timestampsUs = LongArray(capacity)
        private var durationsUs = LongArray(capacity)
        private var keyframes = BooleanArray(capacity)

        fun add(offset: Long, size: Int, timeUs: Long, durationUs: Long, keyframe: Boolean) {
            if (count == offsets.size) grow()
            offsets[count] = offset
            sizes[count] = size
            timestampsUs[count] = timeUs
            durationsUs[count] = durationUs
            keyframes[count] = keyframe
            count++
        }

        private fun grow() {
            val newCapacity = offsets.size * 2
            offsets = offsets.copyOf(newCapacity)
            sizes = sizes.copyOf(newCapacity)
            timestampsUs = timestampsUs.copyOf(newCapacity)
            durationsUs = durationsUs.copyOf(newCapacity)
            keyframes = keyframes.copyOf(newCapacity)
        }

        fun buildTable(durationUs: Long): Mp4SampleTable {
            val o = offsets.copyOf(count)
            val s = sizes.copyOf(count)
            val t = timestampsUs.copyOf(count)
            val d = durationsUs.copyOf(count)
            val k = keyframes.copyOf(count)
            var allSync = true
            val syncList = ArrayList<Int>()
            for (index in 0 until count) {
                if (k[index]) {
                    syncList += index
                } else {
                    allSync = false
                }
            }
            return Mp4SampleTable(
                offsets = o,
                sizes = s,
                timestampsUs = t,
                durationsUs = d,
                keyframes = k,
                hasOnlySyncSamples = allSync,
                syncSampleIndices = if (allSync) IntArray(0) else syncList.toIntArray(),
                durationUs = durationUs,
            )
        }

        fun endTimeUs(): Long? {
            var end = Long.MIN_VALUE
            for (index in 0 until count) {
                val sampleEnd = timestampsUs[index] + durationsUs[index]
                if (sampleEnd > end) end = sampleEnd
            }
            return if (count == 0) null else end
        }
    }

    private class TrackFragmentState(
        var decodeTime: Long = 0L,
    )

    private class TfhdInfo(
        val trackId: Int,
        val duration: Int?,
        val size: Int?,
        val flags: Int?,
        val baseDataOffset: Long?,
        val durationIsEmpty: Boolean,
    )

    private class TrunInfo(
        val sampleCount: Int,
        val dataOffset: Long?,
        val firstSampleFlags: Int?,
        val sampleDurationPresent: Boolean,
        val sampleSizePresent: Boolean,
        val sampleFlagsPresent: Boolean,
        val sampleCompositionOffsetPresent: Boolean,
    )

    fun buildTable(
        source: RandomAccessSource,
        init: Mp4FragmentInit,
        moofs: List<Mp4SourceBox>,
    ): Mp4FragmentTable {
        val arrays = SampleArrays()
        val moofStarts = LongArray(moofs.size)
        val moofFirstSampleIndices = IntArray(moofs.size)
        val state = TrackFragmentState()
        val edtsOffset = editListOffset(init)
        for ((moofIndex, moofBox) in moofs.withIndex()) {
            if (moofBox.size > Int.MAX_VALUE.toLong()) {
                throw DemuxException.MalformedContainer("moof 体积过大：${moofBox.size}")
            }
            val moofData = if (moofBox.size > 0L) {
                source.readBytes(moofBox.start, moofBox.size.toInt())
            } else {
                ByteArray(0)
            }
            val moof = Mp4Box(Mp4Type.moof, 0, moofBox.headerSize, moofBox.size.toInt())
            moofStarts[moofIndex] = moofBox.start
            moofFirstSampleIndices[moofIndex] = arrays.count
            val trafs = findChildrenOfType(moofData, moof, Mp4Type.traf)
            for (traf in trafs) {
                parseTraf(
                    data = moofData,
                    traf = traf,
                    moofStart = moofBox.start,
                    init = init,
                    state = state,
                    edtsOffset = edtsOffset,
                    arrays = arrays,
                )
            }
        }
        val endTimeUs = arrays.endTimeUs()
        val table = arrays.buildTable(durationUs = endTimeUs ?: 0L)
        return Mp4FragmentTable(
            table = table,
            moofStarts = moofStarts,
            moofFirstSampleIndices = moofFirstSampleIndices,
        )
    }

    private fun parseTraf(
        data: ByteArray,
        traf: Mp4Box,
        moofStart: Long,
        init: Mp4FragmentInit,
        state: TrackFragmentState,
        edtsOffset: Long,
        arrays: SampleArrays,
    ) {
        var tfhdBox: Mp4Box? = null
        var tfdtBox: Mp4Box? = null
        val truns = ArrayList<Mp4Box>()
        for (child in childrenOf(data, traf)) {
            when (child.type) {
                Mp4Type.tfhd -> if (tfhdBox == null) tfhdBox = child
                Mp4Type.tfdt -> tfdtBox = child
                Mp4Type.trun -> truns += child
                Mp4Type.senc, Mp4Type.saiz -> {
                    throw DemuxException.UnsupportedContainer("加密的分片 MP4 暂未支持")
                }
            }
        }
        val tfhd = tfhdBox ?: malformedBox("分片 traf 缺少 tfhd")
        val tfhdInfo = parseTfhd(data, tfhd)
        if (tfhdInfo.trackId != init.trackId) return

        val basePosition = tfhdInfo.baseDataOffset ?: moofStart
        if (tfdtBox != null) {
            state.decodeTime = parseTfdt(data, tfdtBox)
        }
        if (tfhdInfo.durationIsEmpty) return
        var runCursor = basePosition
        var decodeTime = state.decodeTime
        for (trunBox in truns) {
            val trun = parseTrun(data, trunBox)
            if (trun.sampleCount == 0) continue
            val dataStart = trun.dataOffset?.let { basePosition + it } ?: runCursor
            var sampleOffset = dataStart
            val cursor = Mp4Cursor(data, trunBox.payloadStart, trunBox.end)
            // 跳过 trun 头部字段，定位到逐样本字段起始
            cursor.skip(4) // version/flags
            cursor.skip(4) // sample_count
            if (trun.dataOffset != null) cursor.skip(4)
            if (trun.firstSampleFlags != null) cursor.skip(4)
            for (sampleIndex in 0 until trun.sampleCount) {
                if (arrays.count >= MAX_SAMPLE_COUNT) {
                    malformedBox("分片样本总数超出上限：$MAX_SAMPLE_COUNT")
                }
                val duration = if (trun.sampleDurationPresent) {
                    readIntChecked(cursor, "trun 样本时长")
                } else {
                    tfhdInfo.duration
                        ?: init.defaults.duration
                        ?: malformedBox("分片样本缺少默认时长")
                }
                val size = if (trun.sampleSizePresent) {
                    readIntChecked(cursor, "trun 样本大小")
                } else {
                    tfhdInfo.size
                        ?: init.defaults.size
                        ?: malformedBox("分片样本缺少默认大小")
                }
                val sampleFlags = when {
                    trun.sampleFlagsPresent -> cursor.i32()
                    sampleIndex == 0 && trun.firstSampleFlags != null -> trun.firstSampleFlags
                    else -> tfhdInfo.flags ?: init.defaults.flags ?: 0
                }
                val compositionOffset = if (trun.sampleCompositionOffsetPresent) {
                    cursor.i32().toLong()
                } else {
                    0L
                }
                val presentationTicks = decodeTime + compositionOffset - edtsOffset
                val timeUs = Mp4SampleTables.scaleLargeValue(
                    presentationTicks,
                    1_000_000L,
                    init.trackTimescale,
                )
                val durationUs = Mp4SampleTables.scaleLargeValue(
                    duration.toLong(),
                    1_000_000L,
                    init.trackTimescale,
                )
                val keyframe = ((sampleFlags ushr 16) and 1) == 0
                arrays.add(sampleOffset, size, timeUs, durationUs, keyframe)
                sampleOffset += size.toLong()
                decodeTime += duration.toLong()
            }
            runCursor = sampleOffset
        }
        state.decodeTime = decodeTime
    }

    private fun parseTfhd(data: ByteArray, box: Mp4Box): TfhdInfo {
        val cursor = Mp4Cursor(data, box.payloadStart, box.end)
        val fullBox = cursor.u32()
        val flags = (fullBox and 0x00FF_FFFFL).toInt()
        val trackId = cursor.u32().toInt()
        val baseDataOffset = if ((flags and 0x000001) != 0) cursor.u64() else null
        if ((flags and 0x000002) != 0) cursor.skip(4)
        val duration = if ((flags and 0x000008) != 0) {
            Mp4FragmentInitParser.readNonNegativeInt(cursor, "tfhd 默认时长")
        } else {
            null
        }
        val size = if ((flags and 0x000010) != 0) {
            Mp4FragmentInitParser.readNonNegativeInt(cursor, "tfhd 默认大小")
        } else {
            null
        }
        val sampleFlags = if ((flags and 0x000020) != 0) cursor.i32() else null
        return TfhdInfo(
            trackId = trackId,
            duration = duration,
            size = size,
            flags = sampleFlags,
            baseDataOffset = baseDataOffset,
            durationIsEmpty = (flags and 0x010000) != 0,
        )
    }

    private fun parseTfdt(data: ByteArray, box: Mp4Box): Long {
        val cursor = Mp4Cursor(data, box.payloadStart, box.end)
        val fullBox = cursor.u32()
        val version = ((fullBox ushr 24) and 0xFF).toInt()
        return when (version) {
            0 -> cursor.u32()
            1 -> cursor.i64()
            else -> malformedBox("tfdt 版本不支持：$version")
        }
    }

    private fun parseTrun(data: ByteArray, box: Mp4Box): TrunInfo {
        val cursor = Mp4Cursor(data, box.payloadStart, box.end)
        val fullBox = cursor.u32()
        val flags = (fullBox and 0x00FF_FFFFL).toInt()
        val sampleCountLong = cursor.u32()
        if (sampleCountLong > MAX_SAMPLE_COUNT) {
            malformedBox("trun 样本数非法：$sampleCountLong")
        }
        val sampleCount = sampleCountLong.toInt()
        val dataOffset = if ((flags and 0x000001) != 0) cursor.i32().toLong() else null
        val firstSampleFlags = if ((flags and 0x000004) != 0) cursor.i32() else null
        val durationPresent = (flags and 0x000100) != 0
        val sizePresent = (flags and 0x000200) != 0
        val flagsPresent = (flags and 0x000400) != 0
        val ctoPresent = (flags and 0x000800) != 0
        val bytesPerSample = (if (durationPresent) 4 else 0) +
            (if (sizePresent) 4 else 0) +
            (if (flagsPresent) 4 else 0) +
            (if (ctoPresent) 4 else 0)
        if (sampleCount > 0 && bytesPerSample > 0 &&
            sampleCount.toLong() * bytesPerSample > cursor.remaining.toLong()
        ) {
            malformedBox("trun 样本字段越过 box 末尾")
        }
        return TrunInfo(
            sampleCount = sampleCount,
            dataOffset = dataOffset,
            firstSampleFlags = firstSampleFlags,
            sampleDurationPresent = durationPresent,
            sampleSizePresent = sizePresent,
            sampleFlagsPresent = flagsPresent,
            sampleCompositionOffsetPresent = ctoPresent,
        )
    }

    private fun readIntChecked(cursor: Mp4Cursor, field: String): Int {
        val value = cursor.u32()
        if (value > Int.MAX_VALUE) malformedBox("$field 超出范围：$value")
        return value.toInt()
    }

    private fun editListOffset(init: Mp4FragmentInit): Long {
        val editList = init.editList ?: return 0L
        if (editList.durations.size != 1) return 0L
        val duration = editList.durations[0]
        val mediaTime = editList.mediaTimes[0]
        if (duration == 0L) return mediaTime
        val editDurationUs = Mp4SampleTables.scaleLargeValue(
            duration,
            1_000_000L,
            init.movieTimescale,
        )
        val mediaTimeUs = Mp4SampleTables.scaleLargeValue(
            mediaTime,
            1_000_000L,
            init.trackTimescale,
        )
        val trackDurationUs = init.trackDurationUs ?: Long.MIN_VALUE
        return if (editDurationUs + mediaTimeUs >= trackDurationUs) mediaTime else 0L
    }

    fun parseSidx(source: RandomAccessSource, box: Mp4SourceBox): Mp4SidxIndex? {
        if (box.size > Int.MAX_VALUE.toLong()) {
            throw DemuxException.MalformedContainer("sidx 体积过大：${box.size}")
        }
        val data = source.readBytes(box.start, box.size.toInt())
        val sidx = Mp4Box(Mp4Type.sidx, 0, box.headerSize, box.size.toInt())
        val cursor = Mp4Cursor(data, sidx.payloadStart, sidx.end)
        val fullBox = cursor.u32()
        val version = ((fullBox ushr 24) and 0xFF).toInt()
        if (version != 0 && version != 1) malformedBox("sidx 版本不支持：$version")
        cursor.skip(4) // reference_ID
        val timescale = cursor.u32()
        if (timescale <= 0L) malformedBox("sidx 时间刻度非法：$timescale")
        val earliestTime = if (version == 0) cursor.u32() else cursor.u64()
        val firstOffset = if (version == 0) cursor.u32() else cursor.u64()
        cursor.skip(2) // reserved
        val referenceCount = cursor.u16()
        val chunks = ArrayList<Mp4SidxChunk>(referenceCount)
        var time = earliestTime
        var timeUs = Mp4SampleTables.scaleLargeValue(time, 1_000_000L, timescale)
        var offset = box.end + firstOffset
        for (index in 0 until referenceCount) {
            val firstInt = cursor.u32()
            if ((firstInt and 0x8000_0000L) != 0L) {
                malformedBox("sidx 间接引用暂未支持")
            }
            val size = firstInt and 0x7FFF_FFFFL
            val duration = cursor.u32()
            cursor.skip(4) // starts_with_SAP / SAP_type / SAP_delta_time
            chunks += Mp4SidxChunk(timeUs = timeUs, offset = offset)
            time += duration
            timeUs = Mp4SampleTables.scaleLargeValue(time, 1_000_000L, timescale)
            offset += size
        }
        return Mp4SidxIndex(chunks = chunks, endTimeUs = if (chunks.isEmpty()) null else timeUs)
    }
}

/** 分片 MP4 定位：有 sidx 按分片索引定位（对齐 Media3 ChunkIndex），无 sidx 不可定位回起点 */
internal class Mp4FragmentSeekIndex(
    private val chunkTimesUs: LongArray,
    private val chunkOffsets: LongArray,
    private val chunkSampleIndices: IntArray,
    private val chunkCount: Int,
    private val firstMediaPosition: Long,
) : Mp4SampleSeekIndex {

    override val isSeekable: Boolean get() = chunkCount > 0

    override fun resolve(timeUs: Long): SeekTarget = resolveSample(timeUs).target

    override fun resolveSample(timeUs: Long): Mp4SampleResolution {
        if (chunkCount == 0) {
            return Mp4SampleResolution(
                sampleIndex = 0,
                target = SeekTarget(
                    timeUs = 0L,
                    byteOffset = firstMediaPosition,
                    exact = timeUs == 0L,
                ),
            )
        }
        var low = 0
        var high = chunkCount - 1
        var found = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (chunkTimesUs[mid] <= timeUs) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        val landedUs = chunkTimesUs[found]
        return Mp4SampleResolution(
            sampleIndex = chunkSampleIndices[found],
            target = SeekTarget(
                timeUs = landedUs,
                byteOffset = chunkOffsets[found],
                exact = landedUs == timeUs,
            ),
        )
    }
}

internal object Mp4FragmentIndexBuilder {

    /** 把 sidx 分片映射回样本表：取起点不早于分片偏移的首个 moof 的首样本 */
    fun resolveChunkSamples(table: Mp4FragmentTable, chunks: List<Mp4SidxChunk>): IntArray {
        val result = IntArray(chunks.size)
        val starts = table.moofStarts
        for ((chunkIndex, chunk) in chunks.withIndex()) {
            var low = 0
            var high = starts.size - 1
            var found = starts.size
            while (low <= high) {
                val mid = (low + high) ushr 1
                if (starts[mid] >= chunk.offset) {
                    found = mid
                    high = mid - 1
                } else {
                    low = mid + 1
                }
            }
            result[chunkIndex] = if (found < starts.size) {
                table.moofFirstSampleIndices[found]
            } else {
                table.table.sampleCount
            }
        }
        return result
    }

    fun streamDuration(
        chunkEndTimeUs: Long?,
        init: Mp4FragmentInit,
        table: Mp4SampleTable,
    ): Long {
        if (chunkEndTimeUs != null) return chunkEndTimeUs
        if (init.mehdDurationUs != null) return init.mehdDurationUs
        if (init.tkhdDurationUs != null) return init.tkhdDurationUs
        if (init.mediaDurationUs != null) return init.mediaDurationUs
        return table.durationUs
    }
}