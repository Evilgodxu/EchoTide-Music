package com.yichao.evilgodxu.data.music.playback.container.amr

import com.yichao.evilgodxu.data.music.playback.container.AmrStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import com.yichao.evilgodxu.data.music.playback.container.readFully
import java.nio.ByteBuffer

/**
 * AMR 裸流解复用：逐帧交付含 TOC 头的完整原始帧，每帧固定 20 ms、时间戳按样本累计换算。
 *
 * 定位落点由 [SeekIndex] 给出（估算时按帧长对齐到不晚于目标时间的帧起点），
 * 定位后以落点时间重建时间基准；截断尾帧与无数据尾部不交付，帧头畸形直接报错。
 */
internal class AmrDemuxer(
    private val source: RandomAccessSource,
    override val info: AudioStreamInfo,
    private val format: AmrStreamFormat,
    private val band: AmrBand,
    override val seekIndex: SeekIndex,
    private val firstFrameOffset: Long,
    private val endOffset: Long,
) : AudioDemuxer {

    private val tocByte: ByteBuffer = ByteBuffer.allocate(1)
    private var nextFrameOffset: Long = firstFrameOffset
    private var timeBaseUs: Long = 0L
    private var samplesSinceBase: Long = 0L
    private var finished: Boolean = false

    override fun seek(timeUs: Long): SeekTarget {
        val target = seekIndex.resolve(timeUs)
        if (!seekIndex.isSeekable) {
            restartAt(firstFrameOffset)
            return target
        }
        if (target.byteOffset >= endOffset) {
            nextFrameOffset = endOffset
            finished = true
            return target
        }
        nextFrameOffset = target.byteOffset.coerceAtLeast(firstFrameOffset)
        timeBaseUs = target.timeUs
        samplesSinceBase = 0L
        finished = false
        return target
    }

    override fun read(packet: PacketBuffer): DemuxRead {
        val payload = packet.payload
        if (finished || nextFrameOffset >= endOffset) return finish(payload)
        val frameSize = AmrHeaders.frameSize(band, readTocByte(nextFrameOffset))
        if (endOffset - nextFrameOffset < frameSize) return finish(payload)
        require(payload.capacity() >= frameSize) {
            "包缓冲容量 ${payload.capacity()} 不足容纳 AMR 帧（$frameSize 字节）"
        }
        payload.clear()
        payload.limit(frameSize)
        source.readFully(nextFrameOffset, payload, frameSize)
        payload.flip()

        val startUs = timeBaseUs + AudioTime.samplesToDurationUs(samplesSinceBase, format.sampleRate)
        samplesSinceBase += band.samplesPerFrame
        val endUs = timeBaseUs + AudioTime.samplesToDurationUs(samplesSinceBase, format.sampleRate)
        packet.timeUs = startUs
        packet.durationUs = endUs - startUs
        packet.isKeyframe = true
        nextFrameOffset += frameSize
        return DemuxRead.Packet
    }

    private fun readTocByte(offset: Long): Int {
        tocByte.clear()
        source.readFully(offset, tocByte, 1)
        return tocByte.get(0).toInt() and 0xFF
    }

    private fun restartAt(offset: Long) {
        nextFrameOffset = offset
        timeBaseUs = 0L
        samplesSinceBase = 0L
        finished = false
    }

    private fun finish(payload: ByteBuffer): DemuxRead {
        finished = true
        payload.clear()
        payload.limit(0)
        return DemuxRead.EndOfStream
    }

    override fun close() {
        source.close()
    }
}