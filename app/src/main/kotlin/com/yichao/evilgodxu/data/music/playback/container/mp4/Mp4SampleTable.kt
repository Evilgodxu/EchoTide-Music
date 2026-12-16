package com.yichao.evilgodxu.data.music.playback.container.mp4

import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import java.math.BigInteger
import kotlin.math.abs
import kotlin.math.max

/** 最终呈现顺序的样本表，时间戳与时长均为微秒 */
internal class Mp4SampleTable(
    val offsets: LongArray,
    val sizes: IntArray,
    val timestampsUs: LongArray,
    val durationsUs: LongArray,
    val keyframes: BooleanArray,
    val hasOnlySyncSamples: Boolean,
    val syncSampleIndices: IntArray,
    val durationUs: Long,
) {
    val sampleCount: Int get() = sizes.size
    val maxSampleSize: Int = sizes.maxOrNull() ?: 0
    val dataStartOffset: Long = offsets.minOrNull() ?: 0L
    val dataEndOffset: Long = if (offsets.isEmpty()) {
        0L
    } else {
        var end = 0L
        for (index in offsets.indices) {
            val sampleEnd = offsets[index] + sizes[index].toLong()
            if (sampleEnd > end) end = sampleEnd
        }
        end
    }
}

internal data class Mp4SampleTableResult(
    val table: Mp4SampleTable,
    val encoderDelaySamples: Int,
    val encoderPaddingSamples: Int,
)

private class RawSampleTable(
    val offsets: LongArray,
    val sizes: IntArray,
    val timestamps: LongArray,
    val durations: LongArray,
    val keyframes: BooleanArray,
    val hasOnlySyncSamples: Boolean,
    val syncSampleIndices: IntArray,
    val durationUnits: Long,
) {
    val sampleCount: Int get() = sizes.size
}

internal object Mp4SampleTables {

    private const val MAX_SAMPLE_COUNT = 32_000_000
    private const val GAPLESS_TRIM_WINDOW = 4
    private const val EDIT_LIST_DURATION_TOLERANCE = 2L

    fun build(
        data: ByteArray,
        stbl: Mp4Box,
        formatSampleRate: Int,
        isAac: Boolean,
        editDurations: LongArray?,
        editMediaTimes: LongArray?,
        movieTimescale: Long,
        trackTimescale: Long,
    ): Mp4SampleTableResult {
        val raw = readRawTable(data, stbl)
        val table = applyEdits(
            raw = raw,
            formatSampleRate = formatSampleRate,
            isAac = isAac,
            editDurations = editDurations,
            editMediaTimes = editMediaTimes,
            movieTimescale = movieTimescale,
            trackTimescale = trackTimescale,
        )
        return table
    }

    private fun readRawTable(data: ByteArray, stbl: Mp4Box): RawSampleTable {
        val sizes = readSampleSizes(data, stbl)
        val sampleCount = sizes.size
        if (sampleCount == 0) {
            return RawSampleTable(
                offsets = LongArray(0),
                sizes = IntArray(0),
                timestamps = LongArray(0),
                durations = LongArray(0),
                keyframes = BooleanArray(0),
                hasOnlySyncSamples = true,
                syncSampleIndices = IntArray(0),
                durationUnits = 0L,
            )
        }
        val timing = readTiming(data, stbl, sampleCount)
        val offsets = expandOffsets(data, stbl, sizes)
        val sync = readSyncSamples(data, stbl, sampleCount)
        return RawSampleTable(
            offsets = offsets,
            sizes = sizes,
            timestamps = timing.timestamps,
            durations = timing.durations,
            keyframes = sync.keyframes,
            hasOnlySyncSamples = sync.hasOnlySyncSamples,
            syncSampleIndices = sync.syncSampleIndices,
            durationUnits = timing.durationUnits,
        )
    }

    private fun readSampleSizes(data: ByteArray, stbl: Mp4Box): IntArray {
        val stsz = findChildOfType(data, stbl, Mp4Type.stsz)
        if (stsz != null) {
            val cursor = Mp4Cursor(data, stsz.payloadStart, stsz.end)
            cursor.skip(4)
            val fixedSize = cursor.u32()
            val sampleCount = readSampleCount(cursor)
            if (fixedSize != 0L) {
                if (fixedSize > Int.MAX_VALUE) malformedBox("stsz 固定样本大小过大：$fixedSize")
                return IntArray(sampleCount) { fixedSize.toInt() }
            }
            val sizes = IntArray(sampleCount)
            for (index in 0 until sampleCount) {
                val size = cursor.u32()
                if (size > Int.MAX_VALUE) malformedBox("stsz 样本大小过大：$size")
                sizes[index] = size.toInt()
            }
            return sizes
        }
        val stz2 = findChildOfType(data, stbl, Mp4Type.stz2)
            ?: malformedBox("MP4 轨缺少 stsz/stz2 样本大小表")
        val cursor = Mp4Cursor(data, stz2.payloadStart, stz2.end)
        cursor.skip(4)
        cursor.skip(3)
        val fieldSize = cursor.u8()
        val sampleCount = readSampleCount(cursor)
        val sizes = IntArray(sampleCount)
        when (fieldSize) {
            4 -> {
                var index = 0
                while (index < sampleCount) {
                    val packed = cursor.u8()
                    sizes[index++] = (packed ushr 4) and 0x0F
                    if (index < sampleCount) sizes[index++] = packed and 0x0F
                }
            }

            8 -> for (index in 0 until sampleCount) sizes[index] = cursor.u8()
            16 -> for (index in 0 until sampleCount) sizes[index] = cursor.u16()
            else -> malformedBox("stz2 字段宽度非法：$fieldSize")
        }
        return sizes
    }

    private fun readSampleCount(cursor: Mp4Cursor): Int {
        val value = cursor.u32()
        if (value > MAX_SAMPLE_COUNT) {
            malformedBox("样本数非法：$value")
        }
        return value.toInt()
    }

    private class TimingResult(
        val timestamps: LongArray,
        val durations: LongArray,
        val durationUnits: Long,
    )

    private fun readTiming(data: ByteArray, stbl: Mp4Box, sampleCount: Int): TimingResult {
        val stts = findChildOfType(data, stbl, Mp4Type.stts)
            ?: malformedBox("MP4 轨缺少 stts 时间表")
        val cursor = Mp4Cursor(data, stts.payloadStart, stts.end)
        cursor.skip(4)
        val entryCount = cursor.u32()
        if (entryCount <= 0L || entryCount > MAX_SAMPLE_COUNT) {
            malformedBox("stts 条目数非法：$entryCount")
        }
        val timestamps = LongArray(sampleCount)
        val durations = LongArray(sampleCount)
        var sampleIndex = 0
        var timestamp = 0L
        var entry = 0
        while (entry < entryCount) {
            val count = cursor.u32()
            val delta = cursor.i32().toLong()
            if (count <= 0L) malformedBox("stts 样本数为 0")
            var repeat = 0L
            while (repeat < count && sampleIndex < sampleCount) {
                timestamps[sampleIndex] = timestamp
                durations[sampleIndex] = delta
                timestamp += delta
                sampleIndex++
                repeat++
            }
            entry++
        }
        if (sampleIndex < sampleCount) {
            malformedBox("stts 条目不足以覆盖全部样本：覆盖 $sampleIndex/$sampleCount")
        }
        var lastOffset = 0L
        val ctts = findChildOfType(data, stbl, Mp4Type.ctts)
        if (ctts != null) {
            val offsetCursor = Mp4Cursor(data, ctts.payloadStart, ctts.end)
            offsetCursor.skip(4)
            val offsetEntryCount = offsetCursor.u32()
            var sample = 0
            var offsetEntry = 0
            while (offsetEntry < offsetEntryCount) {
                val count = offsetCursor.u32()
                val offset = offsetCursor.i32().toLong()
                if (count <= 0L) malformedBox("ctts 样本数为 0")
                var repeat = 0L
                while (repeat < count && sample < sampleCount) {
                    timestamps[sample] += offset
                    lastOffset = offset
                    sample++
                    repeat++
                }
                offsetEntry++
            }
            if (sample < sampleCount) {
                malformedBox("ctts 条目不足以覆盖全部样本：覆盖 $sample/$sampleCount")
            }
        }
        return TimingResult(
            timestamps = timestamps,
            durations = durations,
            durationUnits = timestamp + lastOffset,
        )
    }

    private fun expandOffsets(data: ByteArray, stbl: Mp4Box, sizes: IntArray): LongArray {
        val chunkOffsets = readChunkOffsets(data, stbl)
        if (chunkOffsets.isEmpty()) malformedBox("MP4 轨缺少块偏移表")
        val stsc = findChildOfType(data, stbl, Mp4Type.stsc)
            ?: malformedBox("MP4 轨缺少 stsc 块映射表")
        val cursor = Mp4Cursor(data, stsc.payloadStart, stsc.end)
        cursor.skip(4)
        val entryCount = cursor.u32()
        if (entryCount <= 0L || entryCount > MAX_SAMPLE_COUNT) {
            malformedBox("stsc 条目数非法：$entryCount")
        }
        val firstChunks = LongArray(entryCount.toInt())
        val samplesPerChunk = IntArray(entryCount.toInt())
        var previousFirstChunk = 0L
        for (index in 0 until entryCount.toInt()) {
            val firstChunk = cursor.u32()
            val samples = cursor.u32()
            cursor.skip(4) // sample_description_index
            if (firstChunk <= previousFirstChunk || samples <= 0L || samples > Int.MAX_VALUE) {
                malformedBox("stsc 条目非法：firstChunk=$firstChunk samples=$samples")
            }
            firstChunks[index] = firstChunk
            samplesPerChunk[index] = samples.toInt()
            previousFirstChunk = firstChunk
        }
        if (firstChunks[0] != 1L) malformedBox("stsc 首个块号不是 1：${firstChunks[0]}")

        val offsets = LongArray(sizes.size)
        var sample = 0
        var stscIndex = 0
        var chunk = 1
        while (sample < sizes.size && chunk <= chunkOffsets.size) {
            while (stscIndex + 1 < firstChunks.size && firstChunks[stscIndex + 1] <= chunk) {
                stscIndex++
            }
            if (firstChunks[stscIndex] > chunk) malformedBox("stsc 块号不连续：chunk=$chunk")
            var offset = chunkOffsets[chunk - 1]
            var inChunk = 0
            while (inChunk < samplesPerChunk[stscIndex] && sample < sizes.size) {
                offsets[sample] = offset
                offset += sizes[sample].toLong()
                sample++
                inChunk++
            }
            chunk++
        }
        if (sample < sizes.size) {
            malformedBox("块表不足以容纳全部样本：覆盖 $sample/${sizes.size}")
        }
        return offsets
    }

    private fun readChunkOffsets(data: ByteArray, stbl: Mp4Box): LongArray {
        val stco = findChildOfType(data, stbl, Mp4Type.stco)
        val co64 = findChildOfType(data, stbl, Mp4Type.co64)
        val box = stco ?: co64 ?: malformedBox("MP4 轨缺少 stco/co64 块偏移表")
        val is64 = box.type == Mp4Type.co64
        val cursor = Mp4Cursor(data, box.payloadStart, box.end)
        cursor.skip(4)
        val count = cursor.u32()
        if (count <= 0L || count > MAX_SAMPLE_COUNT) malformedBox("块偏移数量非法：$count")
        val offsets = LongArray(count.toInt())
        for (index in 0 until count.toInt()) {
            offsets[index] = if (is64) cursor.u64() else cursor.u32()
        }
        return offsets
    }

    private class SyncInfo(
        val keyframes: BooleanArray,
        val hasOnlySyncSamples: Boolean,
        val syncSampleIndices: IntArray,
    )

    private fun readSyncSamples(data: ByteArray, stbl: Mp4Box, sampleCount: Int): SyncInfo {
        val stss = findChildOfType(data, stbl, Mp4Type.stss)
        if (stss == null) {
            return SyncInfo(BooleanArray(sampleCount) { true }, true, IntArray(0))
        }
        val cursor = Mp4Cursor(data, stss.payloadStart, stss.end)
        cursor.skip(4)
        val count = cursor.u32()
        if (count == 0L) {
            // 空 stss 按全部为同步样本处理，与 Media3 一致
            return SyncInfo(BooleanArray(sampleCount) { true }, true, IntArray(0))
        }
        if (count > sampleCount.toLong()) malformedBox("stss 同步样本数超过总样本数：$count")
        val indices = IntArray(count.toInt())
        val keyframes = BooleanArray(sampleCount)
        var previous = -1
        for (index in 0 until count.toInt()) {
            val oneBased = cursor.u32()
            if (oneBased <= 0L || oneBased > sampleCount.toLong()) {
                malformedBox("stss 样本号越界：$oneBased")
            }
            val sampleIndex = (oneBased - 1L).toInt()
            if (sampleIndex <= previous) malformedBox("stss 样本号未升序")
            previous = sampleIndex
            indices[index] = sampleIndex
            keyframes[sampleIndex] = true
        }
        return SyncInfo(keyframes, false, indices)
    }

    private fun applyEdits(
        raw: RawSampleTable,
        formatSampleRate: Int,
        isAac: Boolean,
        editDurations: LongArray?,
        editMediaTimes: LongArray?,
        movieTimescale: Long,
        trackTimescale: Long,
    ): Mp4SampleTableResult {
        if (raw.sampleCount == 0) {
            return Mp4SampleTableResult(
                table = Mp4SampleTable(
                    offsets = raw.offsets,
                    sizes = raw.sizes,
                    timestampsUs = LongArray(0),
                    durationsUs = LongArray(0),
                    keyframes = BooleanArray(0),
                    hasOnlySyncSamples = true,
                    syncSampleIndices = IntArray(0),
                    durationUs = 0L,
                ),
                encoderDelaySamples = 0,
                encoderPaddingSamples = 0,
            )
        }
        if (editDurations == null) {
            return noEditResult(raw, trackTimescale)
        }
        val mediaTimes = editMediaTimes
            ?: throw DemuxException.MalformedContainer("elst 缺少 media_time")
        if (editDurations.isEmpty() || editDurations.size != mediaTimes.size) {
            malformedBox("elst 条目数非法：durations=${editDurations.size} mediaTimes=${mediaTimes.size}")
        }
        if (movieTimescale <= 0L || trackTimescale <= 0L) {
            malformedBox("MP4 时间刻度非法：movie=$movieTimescale track=$trackTimescale")
        }
        if (editDurations.size == 1 && raw.sampleCount >= 2) {
            val editStartTime = mediaTimes[0]
            val editEndTime = editStartTime +
                scaleLargeValue(editDurations[0], trackTimescale, movieTimescale)
            val lastIndex = raw.sampleCount - 1
            val lastDuration = raw.durationUnits - raw.timestamps[lastIndex]
            val previousDuration = raw.timestamps[lastIndex] - raw.timestamps[lastIndex - 1]
            val isLastAacSampleShortened = isAac &&
                trackTimescale == formatSampleRate.toLong() &&
                raw.sampleCount >= 3 &&
                raw.timestamps[lastIndex - 1] - raw.timestamps[lastIndex - 2] == previousDuration &&
                lastDuration > 0L &&
                lastDuration < previousDuration
            val decodedDuration = if (isLastAacSampleShortened) {
                raw.timestamps[lastIndex] + previousDuration
            } else {
                raw.durationUnits
            }
            if (canApplyEditWithGaplessInfo(
                    raw.timestamps,
                    decodedDuration,
                    editStartTime,
                    editEndTime,
                )
            ) {
                val movieTimescaleUnit = scaleLargeValue(1L, trackTimescale, movieTimescale)
                val paddingUnits = if (isLastAacSampleShortened &&
                    abs(editEndTime - raw.durationUnits) <= max(1L, movieTimescaleUnit)
                ) {
                    decodedDuration - raw.durationUnits
                } else {
                    max(0L, decodedDuration - editEndTime)
                }
                val encoderDelay = scaleLargeValue(
                    editStartTime - raw.timestamps[0],
                    formatSampleRate.toLong(),
                    trackTimescale,
                )
                val encoderPadding = scaleLargeValue(
                    paddingUnits,
                    formatSampleRate.toLong(),
                    trackTimescale,
                )
                if ((encoderDelay != 0L || encoderPadding != 0L) &&
                    encoderDelay <= Int.MAX_VALUE &&
                    encoderPadding <= Int.MAX_VALUE
                ) {
                    val timestampsUs = LongArray(raw.sampleCount) { index ->
                        scaleToUs(raw.timestamps[index], trackTimescale)
                    }
                    val durationsUs = scaleDurations(raw, trackTimescale)
                    val editedDurationUs = scaleLargeValue(
                        editDurations[0],
                        1_000_000L,
                        movieTimescale,
                    )
                    val table = Mp4SampleTable(
                        offsets = raw.offsets,
                        sizes = raw.sizes,
                        timestampsUs = timestampsUs,
                        durationsUs = durationsUs,
                        keyframes = raw.keyframes,
                        hasOnlySyncSamples = raw.hasOnlySyncSamples,
                        syncSampleIndices = raw.syncSampleIndices,
                        durationUs = editedDurationUs,
                    )
                    return Mp4SampleTableResult(
                        table = table,
                        encoderDelaySamples = encoderDelay.toInt(),
                        encoderPaddingSamples = encoderPadding.toInt(),
                    )
                }
            }
        }
        if (editDurations.size == 1 && editDurations[0] == 0L) {
            val editStartTime = mediaTimes[0]
            val timestampsUs = LongArray(raw.sampleCount) { index ->
                scaleToUs(raw.timestamps[index] - editStartTime, trackTimescale)
            }
            val table = Mp4SampleTable(
                offsets = raw.offsets,
                sizes = raw.sizes,
                timestampsUs = timestampsUs,
                durationsUs = scaleDurations(raw, trackTimescale),
                keyframes = raw.keyframes,
                hasOnlySyncSamples = raw.hasOnlySyncSamples,
                syncSampleIndices = raw.syncSampleIndices,
                durationUs = scaleToUs(raw.durationUnits - editStartTime, trackTimescale),
            )
            return Mp4SampleTableResult(table, 0, 0)
        }
        return generalEditResult(raw, editDurations, mediaTimes, movieTimescale, trackTimescale)
    }

    private fun noEditResult(raw: RawSampleTable, trackTimescale: Long): Mp4SampleTableResult {
        val timestampsUs = LongArray(raw.sampleCount) { index ->
            scaleToUs(raw.timestamps[index], trackTimescale)
        }
        val table = Mp4SampleTable(
            offsets = raw.offsets,
            sizes = raw.sizes,
            timestampsUs = timestampsUs,
            durationsUs = scaleDurations(raw, trackTimescale),
            keyframes = raw.keyframes,
            hasOnlySyncSamples = raw.hasOnlySyncSamples,
            syncSampleIndices = raw.syncSampleIndices,
            durationUs = scaleToUs(raw.durationUnits, trackTimescale),
        )
        return Mp4SampleTableResult(table, 0, 0)
    }

    private class EditSegment(
        val startIndex: Int,
        val endIndex: Int,
        val mediaTime: Long,
    )

    private fun generalEditResult(
        raw: RawSampleTable,
        editDurations: LongArray,
        editMediaTimes: LongArray,
        movieTimescale: Long,
        trackTimescale: Long,
    ): Mp4SampleTableResult {
        val segments = arrayOfNulls<EditSegment>(editDurations.size)
        for (index in editDurations.indices) {
            val mediaTime = editMediaTimes[index]
            if (mediaTime == -1L) continue
            val editDurationTicks = scaleLargeValue(
                editDurations[index],
                trackTimescale,
                movieTimescale,
            )
            val editEnd = mediaTime + editDurationTicks
            val initialStart = floorIndex(raw.timestamps, mediaTime)
            var startIndex = initialStart
            val endIndex = ceilIndex(raw.timestamps, editEnd)
            while (startIndex > 0 && !raw.keyframes[startIndex]) {
                startIndex--
            }
            if (startIndex == 0 && !raw.keyframes[0]) {
                startIndex = initialStart
                while (startIndex < endIndex && !raw.keyframes[startIndex]) {
                    startIndex++
                }
            }
            if (endIndex > startIndex) {
                segments[index] = EditSegment(startIndex, endIndex, mediaTime)
            }
        }
        var outputCount = 0
        for (segment in segments) {
            if (segment != null) outputCount += segment.endIndex - segment.startIndex
        }
        if (outputCount == 0) {
            malformedBox("编辑列表未保留任何音频样本")
        }
        val offsets = LongArray(outputCount)
        val sizes = IntArray(outputCount)
        val timestampsUs = LongArray(outputCount)
        val durationsUs = LongArray(outputCount)
        val keyframes = BooleanArray(outputCount)
        var outputIndex = 0
        var pts = 0L
        for (index in editDurations.indices) {
            val segment = segments[index]
            if (segment != null) {
                val ptsUs = scaleLargeValue(pts, 1_000_000L, movieTimescale)
                for (sourceIndex in segment.startIndex until segment.endIndex) {
                    offsets[outputIndex] = raw.offsets[sourceIndex]
                    sizes[outputIndex] = raw.sizes[sourceIndex]
                    keyframes[outputIndex] = raw.keyframes[sourceIndex]
                    timestampsUs[outputIndex] = ptsUs + scaleToUs(
                        raw.timestamps[sourceIndex] - segment.mediaTime,
                        trackTimescale,
                    )
                    durationsUs[outputIndex] = scaleToUs(raw.durations[sourceIndex], trackTimescale)
                    outputIndex++
                }
            }
            pts += editDurations[index]
        }
        val hasOnlySyncSamples = raw.hasOnlySyncSamples
        val syncIndices = if (hasOnlySyncSamples) {
            IntArray(0)
        } else {
            val list = ArrayList<Int>()
            for (index in keyframes.indices) {
                if (keyframes[index]) list += index
            }
            list.toIntArray()
        }
        val table = Mp4SampleTable(
            offsets = offsets,
            sizes = sizes,
            timestampsUs = timestampsUs,
            durationsUs = durationsUs,
            keyframes = keyframes,
            hasOnlySyncSamples = hasOnlySyncSamples,
            syncSampleIndices = syncIndices,
            durationUs = scaleLargeValue(pts, 1_000_000L, movieTimescale),
        )
        return Mp4SampleTableResult(table, 0, 0)
    }

    private fun scaleDurations(raw: RawSampleTable, trackTimescale: Long): LongArray =
        LongArray(raw.sampleCount) { index -> scaleToUs(raw.durations[index], trackTimescale) }

    private fun canApplyEditWithGaplessInfo(
        timestamps: LongArray,
        duration: Long,
        editStartTime: Long,
        editEndTime: Long,
    ): Boolean {
        val lastIndex = timestamps.size - 1
        val latestDelayIndex = GAPLESS_TRIM_WINDOW.coerceIn(0, lastIndex)
        val earliestPaddingIndex = (timestamps.size - GAPLESS_TRIM_WINDOW).coerceIn(0, lastIndex)
        return timestamps[0] <= editStartTime &&
            editStartTime < timestamps[latestDelayIndex] &&
            timestamps[earliestPaddingIndex] < editEndTime &&
            editEndTime <= duration + EDIT_LIST_DURATION_TOLERANCE
    }

    /** 最大下标满足 timestamps[index] <= target，找不到返回 0（stayInBounds） */
    private fun floorIndex(timestamps: LongArray, target: Long): Int {
        var low = 0
        var high = timestamps.size - 1
        var result = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (timestamps[mid] <= target) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return if (result < 0) 0 else result
    }

    /** 最小下标满足 timestamps[index] >= target，没有返回 size */
    private fun ceilIndex(timestamps: LongArray, target: Long): Int {
        var low = 0
        var high = timestamps.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (timestamps[mid] < target) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        return low
    }

    internal fun scaleToUs(value: Long, timescale: Long): Long =
        scaleLargeValue(value, 1_000_000L, timescale)

    internal fun scaleLargeValue(value: Long, multiplier: Long, divisor: Long): Long {
        if (divisor <= 0L) malformedBox("时间刻度非法：$divisor")
        if (value == 0L || multiplier == 0L) return 0L
        return try {
            Math.multiplyExact(value, multiplier) / divisor
        } catch (_: ArithmeticException) {
            BigInteger.valueOf(value)
                .multiply(BigInteger.valueOf(multiplier))
                .divide(BigInteger.valueOf(divisor))
                .toLong()
        }
    }
}
