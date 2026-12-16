package com.yichao.evilgodxu.data.music.playback.container.aac

import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.Id3v2
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import com.yichao.evilgodxu.data.music.playback.container.readFully
import java.nio.ByteBuffer

/**
 * ADTS 解复用：逐帧交付去头后的 AAC 访问单元，时间戳由样本累计数换算。
 *
 * 定位只改扫描起点并在实际帧头处重设时间基准；帧间 ID3 标签跳过，
 * 损坏帧或截断尾帧不交付，按下一同规格帧续推。
 */
internal class AdtsDemuxer(
    private val source: RandomAccessSource,
    override val info: AudioStreamInfo,
    private val format: AacStreamFormat,
    override val seekIndex: AdtsSeekIndex,
    private val scanner: AdtsFrameScanner,
    private val signature: AdtsStreamSignature,
    private val firstFrameOffset: Long,
    private val endOffset: Long,
) : AudioDemuxer {

    private val header = AdtsFrameHeader()
    private var nextFrameOffset: Long = firstFrameOffset
    private var timeBaseUs: Long = 0L
    private var samplesSinceBase: Long = 0L
    private var finished: Boolean = false
    private var needsSync: Boolean = false
    private var syncFromOffset: Long = firstFrameOffset

    override fun seek(timeUs: Long): SeekTarget {
        val target = seekIndex.resolve(timeUs)
        if (!seekIndex.isSeekable) {
            restartAt(firstFrameOffset)
            return target
        }
        if (target.byteOffset >= endOffset) {
            nextFrameOffset = target.byteOffset
            finished = true
            needsSync = false
            return target
        }
        needsSync = true
        syncFromOffset = target.byteOffset.coerceAtLeast(firstFrameOffset)
        finished = false
        timeBaseUs = 0L
        samplesSinceBase = 0L
        return target
    }

    override fun read(packet: PacketBuffer): DemuxRead {
        val payload = packet.payload
        if (finished) return finish(payload)
        if (needsSync) {
            if (!syncFrom(syncFromOffset)) return finish(payload)
            needsSync = false
        }
        while (true) {
            if (nextFrameOffset >= endOffset) return finish(payload)
            if (!readStreamHeader(nextFrameOffset)) {
                val afterTag = Id3v2.skipTagAt(source, nextFrameOffset)
                if (afterTag > nextFrameOffset) {
                    nextFrameOffset = afterTag
                    continue
                }
                if (!syncFrom(nextFrameOffset + 1L)) return finish(payload)
                continue
            }
            val frameLength = header.frameLength
            if (nextFrameOffset + frameLength > endOffset) return finish(payload)
            val payloadBytes = header.payloadBytes
            require(payload.capacity() >= payloadBytes) {
                "包缓冲容量 ${payload.capacity()} 不足容纳 ADTS 帧载荷（$payloadBytes 字节）"
            }
            payload.clear()
            payload.limit(payloadBytes)
            source.readFully(nextFrameOffset + header.headerBytes, payload, payloadBytes)
            payload.flip()

            val startUs = timeBaseUs + AudioTime.samplesToDurationUs(samplesSinceBase, format.sampleRate)
            samplesSinceBase += AAC_FRAME_SAMPLES * (header.rawDataBlocks + 1)
            val endUs = timeBaseUs + AudioTime.samplesToDurationUs(samplesSinceBase, format.sampleRate)
            packet.timeUs = startUs
            packet.durationUs = endUs - startUs
            packet.isKeyframe = true
            nextFrameOffset += frameLength
            return DemuxRead.Packet
        }
    }

    private fun readStreamHeader(offset: Long): Boolean =
        scanner.readHeaderAt(offset, header) &&
            header.isUsable &&
            AdtsHeaders.matches(header, signature)

    private fun syncFrom(offset: Long): Boolean {
        val found = scanner.findNextFrame(offset, endOffset, signature, header)
        if (found < 0L) return false
        nextFrameOffset = found
        timeBaseUs = seekIndex.timeUsAt(found)
        samplesSinceBase = 0L
        return true
    }

    private fun restartAt(offset: Long) {
        nextFrameOffset = offset
        timeBaseUs = 0L
        samplesSinceBase = 0L
        finished = false
        needsSync = false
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

    private companion object {
        const val AAC_FRAME_SAMPLES = 1_024L
    }
}
