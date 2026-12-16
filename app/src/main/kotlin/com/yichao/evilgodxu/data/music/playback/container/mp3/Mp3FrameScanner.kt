package com.yichao.evilgodxu.data.music.playback.container.mp3

import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.readFully
import java.nio.ByteBuffer

/** MPEG 音频帧头滑动扫描：开流时连续多帧校验，定位/重同步时找匹配当前流规格的帧 */
internal class Mp3FrameScanner(
    private val source: RandomAccessSource,
) {

    private val windowBytes = ByteArray(SCAN_WINDOW_BYTES + HEADER_BYTES)
    private val windowBuffer = ByteBuffer.wrap(windowBytes)
    private val headerBytes = ByteArray(HEADER_BYTES)
    private val headerBuffer = ByteBuffer.wrap(headerBytes)
    private val scratchHeader = MpegAudioFrameHeader()

    fun readHeaderAt(offset: Long, out: MpegAudioFrameHeader): Boolean {
        if (offset < 0L || offset + HEADER_BYTES > source.size) return false
        headerBuffer.clear()
        headerBuffer.limit(HEADER_BYTES)
        source.readFully(offset, headerBuffer, HEADER_BYTES)
        return MpegAudioHeaders.parse(MpegAudioHeaders.readIntBe(headerBytes, 0), out)
    }

    fun findStreamStart(from: Long, limit: Long, out: MpegAudioFrameHeader): Long {
        val bound = minOf(limit, source.size)
        var chunkBase = from
        while (chunkBase < bound) {
            val windowLength = minOf(windowBytes.size.toLong(), source.size - chunkBase).toInt()
            if (windowLength < HEADER_BYTES) return -1L
            windowBuffer.clear()
            windowBuffer.limit(windowLength)
            source.readFully(chunkBase, windowBuffer, windowLength)
            val scanLength = minOf(bound - chunkBase, SCAN_WINDOW_BYTES.toLong()).toInt()
            var index = 0
            while (index < scanLength) {
                if (hasSyncPrefix(index, windowLength) &&
                    MpegAudioHeaders.parse(
                        MpegAudioHeaders.readIntBe(windowBytes, index),
                        out,
                    ) &&
                    isStrongStart(chunkBase + index, out)
                ) {
                    return chunkBase + index
                }
                index++
            }
            chunkBase += scanLength
        }
        return -1L
    }

    fun findNextMatching(
        from: Long,
        limit: Long,
        format: Mp3StreamFormat,
        out: MpegAudioFrameHeader,
    ): Long {
        val bound = minOf(limit, source.size)
        var chunkBase = from
        while (chunkBase < bound) {
            val windowLength = minOf(windowBytes.size.toLong(), source.size - chunkBase).toInt()
            if (windowLength < HEADER_BYTES) return -1L
            windowBuffer.clear()
            windowBuffer.limit(windowLength)
            source.readFully(chunkBase, windowBuffer, windowLength)
            val scanLength = minOf(bound - chunkBase, SCAN_WINDOW_BYTES.toLong()).toInt()
            var index = 0
            while (index < scanLength) {
                if (hasSyncPrefix(index, windowLength) &&
                    MpegAudioHeaders.parse(
                        MpegAudioHeaders.readIntBe(windowBytes, index),
                        out,
                    ) &&
                    MpegAudioHeaders.matchesStream(out, format)
                ) {
                    return chunkBase + index
                }
                index++
            }
            chunkBase += scanLength
        }
        return -1L
    }

    private fun hasSyncPrefix(index: Int, windowLength: Int): Boolean {
        if (index + HEADER_BYTES > windowLength) return false
        val first = windowBytes[index].toInt() and 0xFF
        return first == 0xFF && (windowBytes[index + 1].toInt() and 0xE0) == 0xE0
    }

    private fun isStrongStart(offset: Long, first: MpegAudioFrameHeader): Boolean {
        var position = offset + first.frameSize
        var count = 1
        while (count < REQUIRED_VALID_FRAMES) {
            if (position == source.size) return true
            if (!readHeaderAt(position, scratchHeader)) return false
            if (!MpegAudioHeaders.matchesHeader(scratchHeader, first)) return false
            position += scratchHeader.frameSize
            count++
        }
        return true
    }

    private companion object {
        const val HEADER_BYTES = 4
        const val SCAN_WINDOW_BYTES = 64 * 1024
        const val REQUIRED_VALID_FRAMES = 4
    }
}
