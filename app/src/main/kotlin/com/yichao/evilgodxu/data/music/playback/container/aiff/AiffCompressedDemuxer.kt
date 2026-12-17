package com.yichao.evilgodxu.data.music.playback.container.aiff

import com.yichao.evilgodxu.data.music.playback.container.AiffCompressedStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import com.yichao.evilgodxu.data.music.playback.container.readFully

/**
 * AIFF-C 压缩块解复用：按编码单元交付原始码流。
 *
 * µ-law / A-law 每声道每帧一字节，可按包缓冲容量整帧切块；
 * IMA4 每声道 34 字节固定解出 64 帧，一次只交付一个完整包。
 */
internal class AiffCompressedDemuxer(
    private val source: RandomAccessSource,
    override val info: AudioStreamInfo,
    private val format: AiffCompressedStreamFormat,
    override val seekIndex: SeekIndex,
    private val frameCount: Long,
) : AudioDemuxer {

    private val compression = format.compression
    private val unitBytes = compression.encodedBytesPerUnit(format.channelCount)
    private val unitFrames = compression.framesPerUnit
    private val totalUnits: Long = if (compression.fixedPacket) {
        (frameCount + unitFrames - 1) / unitFrames
    } else {
        frameCount
    }
    private var nextUnit: Long = 0L

    override fun seek(timeUs: Long): SeekTarget {
        val target = seekIndex.resolve(timeUs)
        val relative = (target.byteOffset - info.dataStartOffset).coerceAtLeast(0L)
        nextUnit = (relative / unitBytes).coerceAtMost(totalUnits)
        return target
    }

    override fun read(packet: PacketBuffer): DemuxRead {
        val payload = packet.payload
        val remainingUnits = totalUnits - nextUnit
        if (remainingUnits <= 0L) return finish(payload)
        val remainingBytes = info.dataLengthBytes - (nextUnit * unitBytes).coerceAtMost(info.dataLengthBytes)
        if (remainingBytes < unitBytes) return finish(payload)
        val unitsByCapacity = payload.capacity() / unitBytes
        if (unitsByCapacity <= 0) {
            require(false) { "包缓冲容量 ${payload.capacity()} 不足一个编码单元（$unitBytes 字节）" }
        }
        val maxUnits = if (compression.fixedPacket) 1L else unitsByCapacity.toLong()
        val units = minOf(remainingUnits, remainingBytes / unitBytes, maxUnits)
        val byteCount = (units * unitBytes).toInt()
        payload.clear()
        payload.limit(byteCount)
        source.readFully(info.dataStartOffset + nextUnit * unitBytes, payload, byteCount)
        payload.flip()

        val startFrame = nextUnit * unitFrames
        val frames = minOf(units * unitFrames, frameCount - startFrame)
        val startUs = AudioTime.samplesToDurationUs(startFrame, format.sampleRate)
        val endUs = AudioTime.samplesToDurationUs(startFrame + frames, format.sampleRate)
        packet.timeUs = startUs
        packet.durationUs = endUs - startUs
        packet.isKeyframe = true
        nextUnit += units
        return DemuxRead.Packet
    }

    private fun finish(payload: java.nio.ByteBuffer): DemuxRead {
        payload.clear()
        payload.limit(0)
        return DemuxRead.EndOfStream
    }

    override fun close() {
        source.close()
    }
}

/**
 * AIFF-C 编码单元线性索引：把时间落到单元起点；
 * G.711 单元即单帧，IMA4 落到 64 帧包起点，由播放管线向后丢弃到请求时间。
 */
internal class AiffCompressedSeekIndex(
    private val dataStartOffset: Long,
    private val unitBytes: Int,
    private val unitFrames: Int,
    private val sampleRate: Int,
    private val frameCount: Long,
) : SeekIndex {

    private val durationUs: Long = AudioTime.samplesToDurationUs(frameCount, sampleRate)

    override val isSeekable: Boolean = frameCount > 0L

    override fun resolve(timeUs: Long): SeekTarget {
        val clampedUs = timeUs.coerceIn(0L, durationUs)
        val frame = AudioTime.firstFrameAtOrAfter(clampedUs, sampleRate).coerceIn(0L, frameCount)
        val unit = if (frame >= frameCount && frameCount % unitFrames != 0L) {
            (frameCount + unitFrames - 1) / unitFrames
        } else {
            frame / unitFrames
        }
        val landedFrame = minOf(unit * unitFrames, frameCount)
        val landedUs = AudioTime.samplesToDurationUs(landedFrame, sampleRate)
        return SeekTarget(
            timeUs = landedUs,
            byteOffset = dataStartOffset + unit * unitBytes,
            exact = landedUs == clampedUs,
        )
    }
}