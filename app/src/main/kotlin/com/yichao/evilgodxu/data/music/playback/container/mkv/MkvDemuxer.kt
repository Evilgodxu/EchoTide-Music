package com.yichao.evilgodxu.data.music.playback.container.mkv

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import java.nio.ByteBuffer

/**
 * Matroska 单轨音频解复用：按 Cluster/SimpleBlock/BlockGroup 顺序交付音频帧。
 *
 * - 时间戳：Cluster Timestamp 与块内相对时间码按 TimestampScale 换算，lacing 多帧按 DefaultDuration 推进；
 * - 时长：单帧优先 BlockDuration，其次 PCM 按样本数、DefaultDuration，laced 帧按时间戳差；
 * - 关键帧：音频轨全部视为关键帧（与 Media3 一致）；
 * - 定位：从 Cues 给出的 Cluster 起点重扫，丢弃完全早于请求时间的样本后交付首个跨越或起点不早于请求的样本；
 * - 截断：块/载荷越过源末尾时直接止停，不交付残缺数据。
 */
internal class MkvDemuxer(
    private val source: RandomAccessSource,
    override val info: AudioStreamInfo,
    private val trackNumber: Long,
    private val timecodeScaleNs: Long,
    private val defaultSampleDurationNs: Long,
    private val firstClusterOffset: Long,
    override val seekIndex: SeekIndex,
) : AudioDemuxer {

    private val cursor = EbmlSource(source)
    private val format = info.format
    private val blockHeader = MkvBlockHeader()

    private var inCluster = false
    private var clusterEnd = Long.MAX_VALUE
    private var clusterTimestampUs = NO_TIMESTAMP
    private var finished = false
    private var skipUntilUs = -1L

    private var blockRemaining = 0
    private var blockSampleCount = 0
    private var blockSampleIndex = 0
    private var blockTimeUs = 0L
    private var blockDurationUs = -1L
    private var blockSamplePos = 0L

    init {
        resetTo(firstClusterOffset)
    }

    override fun seek(timeUs: Long): SeekTarget {
        val target = seekIndex.resolve(timeUs)
        if (!seekIndex.isSeekable) {
            resetTo(firstClusterOffset)
            skipUntilUs = -1L
            return target
        }
        val durationUs = info.durationUs
        val clampedUs = if (durationUs != null) {
            timeUs.coerceIn(0L, durationUs)
        } else {
            timeUs.coerceAtLeast(0L)
        }
        if (target.byteOffset >= source.size || (durationUs != null && clampedUs >= durationUs)) {
            clearBlock()
            inCluster = false
            clusterTimestampUs = NO_TIMESTAMP
            cursor.position = source.size
            finished = true
            skipUntilUs = -1L
            return target
        }
        resetTo(target.byteOffset)
        skipUntilUs = clampedUs
        return target
    }

    override fun read(packet: PacketBuffer): DemuxRead {
        val payload = packet.payload
        if (finished) return finish(payload)
        while (true) {
            if (blockRemaining == 0) {
                if (!advanceToBlock()) return finish(payload)
            }
            if (blockRemaining == 0) continue
            val sampleIndex = blockSampleIndex
            val size = blockHeader.sampleSizes[sampleIndex]
            val offset = blockSamplePos
            blockSamplePos += size.toLong()
            blockSampleIndex++
            blockRemaining--
            val timeUs = blockTimeUs + (sampleIndex.toLong() * defaultSampleDurationNs) / 1000L
            val durationUs = sampleDurationUs(sampleIndex, size)
            if (skipUntilUs >= 0L && timeUs < skipUntilUs && timeUs + durationUs <= skipUntilUs) continue
            if (skipUntilUs >= 0L) skipUntilUs = -1L
            if (size <= 0) continue
            if (offset + size > source.size) {
                finished = true
                return finish(payload)
            }
            require(payload.capacity() >= size) {
                "包缓冲容量 ${payload.capacity()} 不足容纳 Matroska 样本（$size 字节）"
            }
            payload.clear()
            payload.limit(size)
            cursor.readIntoAt(offset, payload, size)
            payload.flip()
            packet.timeUs = timeUs
            packet.durationUs = durationUs
            packet.isKeyframe = true
            return DemuxRead.Packet
        }
    }

    override fun close() {
        source.close()
    }

    private fun resetTo(offset: Long) {
        cursor.position = offset
        inCluster = false
        clusterEnd = Long.MAX_VALUE
        clusterTimestampUs = NO_TIMESTAMP
        finished = false
        clearBlock()
    }

    private fun clearBlock() {
        blockRemaining = 0
        blockSampleCount = 0
        blockSampleIndex = 0
        blockDurationUs = -1L
        blockSamplePos = 0L
    }

    private fun finish(payload: ByteBuffer): DemuxRead {
        payload.clear()
        payload.limit(0)
        return DemuxRead.EndOfStream
    }

    private fun sampleDurationUs(sampleIndex: Int, size: Int): Long {
        if (blockSampleCount == 1 && blockDurationUs >= 0L) return blockDurationUs
        if (format is PcmStreamFormat && size > 0 && size % format.frameSize == 0) {
            return AudioTime.samplesToDurationUs((size / format.frameSize).toLong(), format.sampleRate)
        }
        if (defaultSampleDurationNs > 0L) {
            if (sampleIndex < blockSampleCount - 1) {
                val next = ((sampleIndex + 1).toLong() * defaultSampleDurationNs) / 1000L
                val current = (sampleIndex.toLong() * defaultSampleDurationNs) / 1000L
                return next - current
            }
            if (blockDurationUs >= 0L) {
                val offset = (sampleIndex.toLong() * defaultSampleDurationNs) / 1000L
                val remainder = blockDurationUs - offset
                if (remainder > 0L) return remainder
            }
            return defaultSampleDurationNs / 1000L
        }
        if (blockDurationUs >= 0L && blockSampleCount > 0) {
            return blockDurationUs / blockSampleCount
        }
        return 0L
    }

    /** 顺序扫到下一块属于目标轨的音频块；到流末尾或无更多块返回 false */
    private fun advanceToBlock(): Boolean {
        clearBlock()
        while (!finished) {
            if (cursor.position >= source.size) {
                finished = true
                return false
            }
            if (inCluster && cursor.position >= clusterEnd) inCluster = false
            val elementStart = cursor.position
            val header = cursor.readHeader()
            if (header == null) {
                finished = true
                return false
            }
            if (inCluster && MkvId.isLevel1(header.id)) {
                inCluster = false
                cursor.position = elementStart
                continue
            }
            if (!inCluster) {
                if (header.id == MkvId.CLUSTER) {
                    inCluster = true
                    clusterEnd = if (header.isUnknownSize) {
                        Long.MAX_VALUE
                    } else {
                        minOf(header.contentEnd, source.size)
                    }
                    clusterTimestampUs = NO_TIMESTAMP
                    continue
                }
                if (header.isUnknownSize) {
                    finished = true
                    return false
                }
                val end = header.contentStart + header.size
                if (end > source.size) {
                    finished = true
                    return false
                }
                cursor.position = end
                continue
            }
            if (header.isUnknownSize) {
                finished = true
                return false
            }
            val contentEnd = header.contentStart + header.size
            if (contentEnd > source.size) {
                finished = true
                return false
            }
            when (header.id) {
                MkvId.TIMESTAMP -> {
                    if (header.size > 8) ebmlMalformed("Matroska Cluster Timestamp 长度非法：${header.size}")
                    cursor.position = header.contentStart
                    val ticks = cursor.readUInt(header.size.toInt())
                    clusterTimestampUs = scaleTicksToUs(ticks, timecodeScaleNs)
                    cursor.position = contentEnd
                }

                MkvId.SIMPLE_BLOCK -> {
                    if (parseBlock(cursor, header.contentStart, header.size, NO_DURATION)) {
                        cursor.position = contentEnd
                        return true
                    }
                    cursor.position = contentEnd
                }

                MkvId.BLOCK_GROUP -> {
                    parseBlockGroup(header)
                    cursor.position = contentEnd
                    if (blockRemaining > 0) return true
                }

                else -> cursor.position = contentEnd
            }
        }
        return false
    }

    private fun parseBlock(
        cursor: EbmlSource,
        contentStart: Long,
        contentSize: Long,
        durationOverrideUs: Long,
    ): Boolean {
        if (contentSize > Int.MAX_VALUE) ebmlMalformed("Matroska 块过大：$contentSize")
        val matched = MkvBlockParser.parse(cursor, contentStart, contentSize.toInt(), trackNumber, blockHeader)
        if (!matched) return false
        if (clusterTimestampUs == NO_TIMESTAMP) ebmlMalformed("Matroska Cluster 缺少 Timestamp")
        val count = blockHeader.sampleCount
        if (count <= 0) return false
        blockTimeUs = clusterTimestampUs + scaleTicksToUs(blockHeader.timecode.toLong(), timecodeScaleNs)
        blockDurationUs = durationOverrideUs
        blockSampleCount = count
        blockRemaining = count
        blockSampleIndex = 0
        blockSamplePos = contentStart + blockHeader.headerSize
        return true
    }

    private fun parseBlockGroup(group: EbmlHeader) {
        val groupEnd = group.contentStart + group.size
        var blockStart = -1L
        var blockSize = 0L
        var durationUs = NO_DURATION
        cursor.position = group.contentStart
        while (cursor.position < groupEnd) {
            val child = cursor.readHeader() ?: ebmlMalformed("BlockGroup 子元素截断")
            if (child.isUnknownSize || child.contentStart + child.size > groupEnd) {
                ebmlMalformed("BlockGroup 子元素越界")
            }
            when (child.id) {
                MkvId.BLOCK -> if (blockStart < 0L) {
                    blockStart = child.contentStart
                    blockSize = child.size
                }

                MkvId.BLOCK_DURATION -> {
                    if (child.size > 8) ebmlMalformed("Matroska BlockDuration 长度非法：${child.size}")
                    cursor.position = child.contentStart
                    val ticks = cursor.readUInt(child.size.toInt())
                    if (ticks < 0L) ebmlMalformed("Matroska BlockDuration 为负：$ticks")
                    durationUs = scaleTicksToUs(ticks, timecodeScaleNs)
                }
            }
            cursor.position = child.contentStart + child.size
        }
        if (blockStart >= 0L) {
            parseBlock(cursor, blockStart, blockSize, durationUs)
        }
    }

    private companion object {
        const val NO_TIMESTAMP = Long.MIN_VALUE
        const val NO_DURATION = -1L
    }
}