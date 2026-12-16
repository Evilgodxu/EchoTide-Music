package com.yichao.evilgodxu.data.music.playback.container.aac

import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.readFully
import java.nio.ByteBuffer

/**
 * ADTS 同步与帧头扫描。
 *
 * 开流按连续多帧一致性确认同步点，定位与损坏恢复时只接受同流规格且后续仍衔接的帧；
 * 稳态帧头读取与连续帧均值统计都复用窗口缓冲，不按帧分配。
 */
internal class AdtsFrameScanner(
    private val source: RandomAccessSource,
) {

    private val windowBytes = ByteArray(WINDOW_BYTES)
    private val windowBuffer = ByteBuffer.wrap(windowBytes)
    private val headerBytes = ByteArray(AdtsHeaders.MIN_HEADER_BYTES)
    private val headerBuffer = ByteBuffer.wrap(headerBytes)
    private val nextHeader = AdtsFrameHeader()

    fun readHeaderAt(offset: Long, out: AdtsFrameHeader): Boolean {
        if (offset < 0L || offset + AdtsHeaders.MIN_HEADER_BYTES > source.size) return false
        headerBuffer.clear()
        headerBuffer.limit(AdtsHeaders.MIN_HEADER_BYTES)
        source.readFully(offset, headerBuffer, AdtsHeaders.MIN_HEADER_BYTES)
        return AdtsHeaders.parse(headerBytes, 0, out)
    }

    fun findStreamStart(from: Long, limit: Long, out: AdtsFrameHeader): Long =
        scan(from, limit, signature = null, out = out)

    fun findNextFrame(
        from: Long,
        limit: Long,
        signature: AdtsStreamSignature,
        out: AdtsFrameHeader,
    ): Long = scan(from, limit, signature, out)

    /** 统计从首帧起连续合法帧的平均帧长；遇到规格变化、间隔标签或截断帧停止 */
    fun averageFrameSize(firstFrameOffset: Long, firstHeader: AdtsFrameHeader, maxFrames: Int): Int {
        var totalBytes = 0L
        var frameCount = 0
        var cursor = firstFrameOffset
        var frameLength = firstHeader.frameLength
        var windowBase = 0L
        var windowLength = 0
        while (frameCount < maxFrames) {
            if (cursor + frameLength > source.size) break
            totalBytes += frameLength
            frameCount++
            cursor += frameLength
            if (frameCount == maxFrames) break
            if (cursor + AdtsHeaders.MIN_HEADER_BYTES > source.size) break
            val relative = cursor - windowBase
            if (windowLength == 0 || relative < 0 || relative + AdtsHeaders.MIN_HEADER_BYTES > windowLength) {
                windowLength = minOf(WINDOW_BYTES.toLong(), source.size - cursor).toInt()
                loadWindow(cursor, windowLength)
                windowBase = cursor
                if (!parseNextFrame(firstHeader, relative = 0)) break
            } else if (!parseNextFrame(firstHeader, relative.toInt())) {
                break
            }
            frameLength = nextHeader.frameLength
        }
        return if (frameCount == 0) 0 else (totalBytes / frameCount).toInt()
    }

    private fun scan(
        from: Long,
        limit: Long,
        signature: AdtsStreamSignature?,
        out: AdtsFrameHeader,
    ): Long {
        val bound = minOf(limit, source.size)
        var chunkBase = from
        while (chunkBase < bound) {
            val windowLength = minOf(WINDOW_BYTES.toLong(), source.size - chunkBase).toInt()
            if (windowLength < 2) return -1L
            loadWindow(chunkBase, windowLength)
            val scanLength = minOf(SCAN_BYTES.toLong(), bound - chunkBase).toInt()
            var index = 0
            while (index < scanLength && index + 1 < windowLength) {
                val firstByte = windowBytes[index].toInt() and 0xFF
                if (firstByte == 0xFF) {
                    val secondByte = windowBytes[index + 1].toInt() and 0xFF
                    if (AdtsHeaders.isSyncPrefix(firstByte, secondByte)) {
                        val candidate = chunkBase + index
                        if (parseCandidate(candidate, chunkBase, windowLength, out) &&
                            isCandidateAccepted(candidate, signature, out)
                        ) {
                            return candidate
                        }
                    }
                }
                index++
            }
            chunkBase += scanLength
        }
        return -1L
    }

    private fun loadWindow(base: Long, length: Int) {
        windowBuffer.clear()
        windowBuffer.limit(length)
        source.readFully(base, windowBuffer, length)
    }

    private fun parseCandidate(
        candidate: Long,
        windowBase: Long,
        windowLength: Int,
        out: AdtsFrameHeader,
    ): Boolean {
        val relative = (candidate - windowBase).toInt()
        return if (relative >= 0 && relative + AdtsHeaders.MIN_HEADER_BYTES <= windowLength) {
            AdtsHeaders.parse(windowBytes, relative, out)
        } else {
            readHeaderAt(candidate, out)
        }
    }

    private fun parseNextFrame(firstHeader: AdtsFrameHeader, relative: Int): Boolean =
        AdtsHeaders.parse(windowBytes, relative, nextHeader) &&
            nextHeader.isUsable &&
            AdtsHeaders.sameSignature(firstHeader, nextHeader)

    private fun isCandidateAccepted(
        candidate: Long,
        signature: AdtsStreamSignature?,
        header: AdtsFrameHeader,
    ): Boolean {
        if (!header.isUsable) return false
        if (candidate + header.frameLength > source.size) return false
        if (signature != null) {
            return AdtsHeaders.matches(header, signature) && nextFrameFollows(candidate + header.frameLength, signature)
        }
        return chainMatches(candidate, header, REQUIRED_CHAIN_FRAMES)
    }

    private fun chainMatches(offset: Long, first: AdtsFrameHeader, requiredFrames: Int): Boolean {
        var cursor = offset + first.frameLength
        var matched = 1
        while (matched < requiredFrames) {
            if (cursor + AdtsHeaders.MIN_HEADER_BYTES > source.size) return false
            if (!readHeaderAt(cursor, nextHeader) || !nextHeader.isUsable) return false
            if (!AdtsHeaders.sameSignature(first, nextHeader)) return false
            if (cursor + nextHeader.frameLength > source.size) return false
            cursor += nextHeader.frameLength
            matched++
        }
        return true
    }

    /** 重同步候选之后必须是同规格下一帧、ID3 标签或文件尾，避免锁进载荷里的伪同步 */
    private fun nextFrameFollows(nextOffset: Long, signature: AdtsStreamSignature): Boolean {
        if (nextOffset == source.size) return true
        if (startsId3Tag(nextOffset)) return true
        if (nextOffset + AdtsHeaders.MIN_HEADER_BYTES > source.size) return false
        if (!readHeaderAt(nextOffset, nextHeader)) return false
        return nextHeader.isUsable && AdtsHeaders.matches(nextHeader, signature)
    }

    private fun startsId3Tag(offset: Long): Boolean {
        if (offset < 0L || offset + ID3_MAGIC_BYTES > source.size) return false
        headerBuffer.clear()
        headerBuffer.limit(ID3_MAGIC_BYTES)
        source.readFully(offset, headerBuffer, ID3_MAGIC_BYTES)
        return headerBytes[0] == ID3_I &&
            headerBytes[1] == ID3_D &&
            headerBytes[2] == ID3_3
    }

    private companion object {
        const val WINDOW_BYTES = 64 * 1024
        const val SCAN_BYTES = 64 * 1024
        const val REQUIRED_CHAIN_FRAMES = 4
        const val ID3_MAGIC_BYTES = 3
        const val ID3_I = 0x49.toByte()
        const val ID3_D = 0x44.toByte()
        const val ID3_3 = 0x33.toByte()
    }
}
