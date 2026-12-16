package com.yichao.evilgodxu.data.music.playback.container.mp3

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import com.yichao.evilgodxu.data.music.playback.container.readFully

/** MP3 解复用：逐帧交付，定位后按索引给出的字节位置重同步到帧头再续推时间基准 */
internal class Mp3Demuxer(
    private val source: RandomAccessSource,
    override val info: AudioStreamInfo,
    private val format: Mp3StreamFormat,
    override val seekIndex: Mp3SeekIndex,
    private val scanner: Mp3FrameScanner,
    private val audioStartOffset: Long,
    private val endOffset: Long,
) : AudioDemuxer {

    private val header = MpegAudioFrameHeader()
    private var frameOffset: Long = audioStartOffset
    private var timeBaseUs: Long = 0L
    private var samplesSinceBase: Long = 0L
    private var finished: Boolean = false
    private var needsSync: Boolean = false
    private var syncFromOffset: Long = audioStartOffset

    override fun seek(timeUs: Long): SeekTarget {
        val target = seekIndex.resolve(timeUs)
        if (!seekIndex.isSeekable) {
            restartAt(audioStartOffset)
            return target
        }
        if (target.byteOffset >= endOffset) {
            frameOffset = target.byteOffset
            finished = true
            needsSync = false
            return target
        }
        needsSync = true
        syncFromOffset = target.byteOffset.coerceAtLeast(info.dataStartOffset)
        finished = false
        timeBaseUs = 0L
        samplesSinceBase = 0L
        return target
    }

    override fun read(packet: PacketBuffer): DemuxRead {
        val payload = packet.payload
        if (finished) {
            payload.clear()
            payload.limit(0)
            return DemuxRead.EndOfStream
        }
        if (needsSync) {
            val found = scanner.findNextMatching(syncFromOffset, endOffset, format, header)
            if (found < 0L) {
                finish(payload)
                return DemuxRead.EndOfStream
            }
            frameOffset = found
            timeBaseUs = seekIndex.timeUsAt(found)
            samplesSinceBase = 0L
            needsSync = false
        } else if (frameOffset >= endOffset) {
            finish(payload)
            return DemuxRead.EndOfStream
        } else if (!scanner.readHeaderAt(frameOffset, header) ||
            !MpegAudioHeaders.matchesStream(header, format)
        ) {
            val found = scanner.findNextMatching(frameOffset + 1L, endOffset, format, header)
            if (found < 0L) {
                finish(payload)
                return DemuxRead.EndOfStream
            }
            frameOffset = found
            timeBaseUs = seekIndex.timeUsAt(found)
            samplesSinceBase = 0L
        }
        val frameSize = header.frameSize
        if (frameOffset + frameSize > endOffset) {
            finish(payload)
            return DemuxRead.EndOfStream
        }
        require(payload.capacity() >= frameSize) {
            "包缓冲容量 ${payload.capacity()} 不足容纳 MP3 帧（$frameSize 字节）"
        }
        payload.clear()
        payload.limit(frameSize)
        source.readFully(frameOffset, payload, frameSize)
        payload.flip()

        val startUs = timeBaseUs + AudioTime.samplesToDurationUs(samplesSinceBase, format.sampleRate)
        samplesSinceBase += format.samplesPerFrame.toLong()
        val endUs = timeBaseUs + AudioTime.samplesToDurationUs(samplesSinceBase, format.sampleRate)
        packet.timeUs = startUs
        packet.durationUs = endUs - startUs
        packet.isKeyframe = true
        frameOffset += frameSize
        return DemuxRead.Packet
    }

    private fun restartAt(offset: Long) {
        frameOffset = offset
        timeBaseUs = 0L
        samplesSinceBase = 0L
        finished = false
        needsSync = false
    }

    private fun finish(payload: java.nio.ByteBuffer) {
        finished = true
        payload.clear()
        payload.limit(0)
    }

    override fun close() {
        source.close()
    }
}
