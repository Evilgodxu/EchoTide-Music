package com.yichao.evilgodxu.data.music.playback.container.mp4

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource

/** 分片 MP4/M4A 打开：解析初始化段、顺序展开全部分片样本并组装统一样本表 */
internal object Mp4FragmentContainer {

    fun open(
        source: RandomAccessSource,
        moovData: ByteArray,
        moovBox: Mp4Box,
        scan: Mp4TopScan,
    ): AudioDemuxer? {
        val init = Mp4FragmentInitParser.parse(moovData, moovBox) ?: return null
        val fragments = Mp4FragmentParser.buildTable(source, init, scan.moofs)
        val table = fragments.table
        if (table.sampleCount == 0) return null

        val chunks = ArrayList<Mp4SidxChunk>()
        var chunkEndTimeUs: Long? = null
        val seenFirstTimes = HashSet<Long>()
        for (sidxBox in scan.sidxs) {
            val index = Mp4FragmentParser.parseSidx(source, sidxBox) ?: continue
            if (index.chunks.isEmpty()) continue
            if (seenFirstTimes.add(index.chunks[0].timeUs)) {
                chunks += index.chunks
                chunkEndTimeUs = index.endTimeUs ?: chunkEndTimeUs
            }
        }

        val chunkSampleIndices = Mp4FragmentIndexBuilder.resolveChunkSamples(fragments, chunks)
        val chunkTimesUs = LongArray(chunks.size) { chunks[it].timeUs }
        val chunkOffsets = LongArray(chunks.size) { chunks[it].offset }
        val seekIndex = Mp4FragmentSeekIndex(
            chunkTimesUs = chunkTimesUs,
            chunkOffsets = chunkOffsets,
            chunkSampleIndices = chunkSampleIndices,
            chunkCount = chunks.size,
            firstMediaPosition = scan.firstMediaPosition ?: scan.moofs.first().start,
        )
        val durationUs = Mp4FragmentIndexBuilder.streamDuration(chunkEndTimeUs, init, table)
        val info = AudioStreamInfo(
            format = init.format,
            dataStartOffset = table.dataStartOffset,
            dataLengthBytes = (table.dataEndOffset - table.dataStartOffset).coerceAtLeast(0L),
            durationUs = durationUs,
            encoderDelaySamples = 0,
            encoderPaddingSamples = 0,
        )
        return Mp4Demuxer(
            source = source,
            info = info,
            table = table,
            seekIndex = seekIndex,
        )
    }
}