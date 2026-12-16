package com.yichao.evilgodxu.data.music.playback.container.mp4

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import com.yichao.evilgodxu.data.music.playback.container.readFully

/** MP4 样本读取：按样本表顺序交付,尾部越界样本止停且不交付残缺数据 */
internal class Mp4Demuxer(
    private val source: RandomAccessSource,
    override val info: AudioStreamInfo,
    private val table: Mp4SampleTable,
    override val seekIndex: Mp4SampleSeekIndex,
) : AudioDemuxer {

    private var sampleIndex: Int = 0
    private var finished: Boolean = false

    override fun seek(timeUs: Long): SeekTarget {
        val resolution = seekIndex.resolveSample(timeUs)
        sampleIndex = resolution.sampleIndex
        finished = false
        return resolution.target
    }

    override fun read(packet: PacketBuffer): DemuxRead {
        val payload = packet.payload
        if (finished || sampleIndex >= table.sampleCount) return finish(payload)
        val offset = table.offsets[sampleIndex]
        val size = table.sizes[sampleIndex]
        if (offset < 0L || size < 0 || offset > source.size ||
            size.toLong() > source.size - offset
        ) {
            return finish(payload)
        }
        require(payload.capacity() >= size) {
            "包缓冲容量 ${payload.capacity()} 不足容纳 MP4 样本（$size 字节）"
        }
        payload.clear()
        payload.limit(size)
        if (size > 0) source.readFully(offset, payload, size)
        payload.flip()
        packet.timeUs = table.timestampsUs[sampleIndex]
        packet.durationUs = table.durationsUs[sampleIndex]
        packet.isKeyframe = table.keyframes[sampleIndex]
        sampleIndex++
        return DemuxRead.Packet
    }

    private fun finish(payload: java.nio.ByteBuffer): DemuxRead {
        finished = true
        payload.clear()
        payload.limit(0)
        return DemuxRead.EndOfStream
    }

    override fun close() {
        source.close()
    }
}
