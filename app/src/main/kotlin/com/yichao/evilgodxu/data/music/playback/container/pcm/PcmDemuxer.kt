package com.yichao.evilgodxu.data.music.playback.container.pcm

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import com.yichao.evilgodxu.data.music.playback.container.readFully

/**
 * 定长帧线性 PCM 的解复用：按调用方包缓冲容量整帧切块，样本字节原样交付。
 * 每块时间戳取起始帧位置，定位只改内部游标，不重新解析容器。
 */
internal class PcmDemuxer(
    private val source: RandomAccessSource,
    override val info: AudioStreamInfo,
    private val format: PcmStreamFormat,
    override val seekIndex: SeekIndex,
) : AudioDemuxer {

    private val frameSize: Int = format.frameSize

    /** 相对 data 起点的已交付字节数，须与帧边界对齐 */
    private var deliveredBytes: Long = 0L

    override fun seek(timeUs: Long): SeekTarget {
        val target = seekIndex.resolve(timeUs)
        deliveredBytes = target.byteOffset - info.dataStartOffset
        return target
    }

    override fun read(packet: PacketBuffer): DemuxRead {
        val payload = packet.payload
        require(payload.capacity() >= frameSize) {
            "包缓冲容量 ${payload.capacity()} 不足一帧（$frameSize 字节）"
        }
        val remaining = info.dataLengthBytes - deliveredBytes
        if (remaining < frameSize) {
            payload.clear()
            payload.limit(0)
            return DemuxRead.EndOfStream
        }
        val chunkBytes = (minOf(remaining, payload.capacity().toLong()) / frameSize * frameSize).toInt()
        payload.clear()
        payload.limit(chunkBytes)
        source.readFully(info.dataStartOffset + deliveredBytes, payload, chunkBytes)
        payload.flip()

        val startFrame = deliveredBytes / frameSize
        val frameCount = chunkBytes / frameSize
        val startUs = AudioTime.samplesToDurationUs(startFrame, format.sampleRate)
        val endUs = AudioTime.samplesToDurationUs(startFrame + frameCount, format.sampleRate)
        packet.timeUs = startUs
        packet.durationUs = endUs - startUs
        packet.isKeyframe = true
        deliveredBytes += chunkBytes
        return DemuxRead.Packet
    }

    override fun close() {
        source.close()
    }
}
