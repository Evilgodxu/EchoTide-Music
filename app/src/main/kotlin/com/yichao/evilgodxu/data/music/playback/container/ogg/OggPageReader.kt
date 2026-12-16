package com.yichao.evilgodxu.data.music.playback.container.ogg

import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.readFully
import java.nio.ByteBuffer

/** 解析后的 Ogg 页头；[laces] 仅在页头有效时填写，页数据位于读取器的复用缓冲中 */
internal class OggPageHeader {
    var offset: Long = 0L
    var type: Int = 0
    var granulePosition: Long = -1L
    var serialNumber: Long = 0L
    var sequenceNumber: Long = 0L
    var checksum: Long = 0L
    var segmentCount: Int = 0
    var headerSize: Int = 0
    var bodySize: Int = 0
    val laces = IntArray(MAX_SEGMENT_COUNT)

    val isContinued: Boolean get() = (type and TYPE_CONTINUED) != 0
    val isBos: Boolean get() = (type and TYPE_BOS) != 0
    val isEos: Boolean get() = (type and TYPE_EOS) != 0
    val pageEnd: Long get() = offset + headerSize + bodySize

    companion object {
        const val TYPE_CONTINUED = 0x01
        const val TYPE_BOS = 0x02
        const val TYPE_EOS = 0x04
        const val EMPTY_HEADER_BYTES = 27
        const val MAX_SEGMENT_COUNT = 255
        const val MAX_PAGE_BODY_BYTES = MAX_SEGMENT_COUNT * 255
        const val MAX_PAGE_SIZE = EMPTY_HEADER_BYTES + MAX_SEGMENT_COUNT + MAX_PAGE_BODY_BYTES
    }
}

/**
 * Ogg 物理页读取与校验。
 *
 * 每次成功读取都会校验捕获模式、版本、长度边界与整页 CRC，只有校验通过的页才写入
 * [header] 与 [body]；损坏页、页间垃圾与截断尾页由扫描逻辑跳过，供上层按需恢复。
 */
internal class OggPageReader(
    private val source: RandomAccessSource,
) {

    val header = OggPageHeader()
    val body = ByteArray(OggPageHeader.MAX_PAGE_BODY_BYTES)

    private val headerBytes = ByteArray(OggPageHeader.EMPTY_HEADER_BYTES)
    private val headerBuffer = ByteBuffer.wrap(headerBytes)
    private val lacesBytes = ByteArray(OggPageHeader.MAX_SEGMENT_COUNT)
    private val lacesBuffer = ByteBuffer.wrap(lacesBytes)
    private val bodyBuffer = ByteBuffer.wrap(body)
    private val scanBytes = ByteArray(SCAN_WINDOW_BYTES)
    private val scanBuffer = ByteBuffer.wrap(scanBytes)
    private val reverseBytes = ByteArray(SCAN_WINDOW_BYTES)
    private val reverseBuffer = ByteBuffer.wrap(reverseBytes)

    /** 读取 [offset] 处的完整合法页；遇到非页头、截断或 CRC 不符返回 false */
    fun loadPageAt(offset: Long): Boolean {
        if (offset < 0L || source.size - offset < OggPageHeader.EMPTY_HEADER_BYTES) return false
        headerBuffer.clear()
        headerBuffer.limit(OggPageHeader.EMPTY_HEADER_BYTES)
        source.readFully(offset, headerBuffer, OggPageHeader.EMPTY_HEADER_BYTES)
        if (!isCapturePattern(headerBytes, 0)) return false
        if ((headerBytes[4].toInt() and 0xFF) != 0) return false
        val segmentCount = headerBytes[26].toInt() and 0xFF
        val headerSize = OggPageHeader.EMPTY_HEADER_BYTES + segmentCount
        if (source.size - offset < headerSize.toLong()) return false
        if (segmentCount > 0) {
            lacesBuffer.clear()
            lacesBuffer.limit(segmentCount)
            source.readFully(
                offset + OggPageHeader.EMPTY_HEADER_BYTES,
                lacesBuffer,
                segmentCount,
            )
        }
        var bodySize = 0
        for (index in 0 until segmentCount) {
            bodySize += lacesBytes[index].toInt() and 0xFF
        }
        if (source.size - offset - headerSize.toLong() < bodySize.toLong()) return false
        if (bodySize > 0) {
            bodyBuffer.clear()
            bodyBuffer.limit(bodySize)
            source.readFully(offset + headerSize.toLong(), bodyBuffer, bodySize)
        }
        val checksum = readUInt32Le(headerBytes, 22)
        val crc = crcOf(headerBytes, segmentCount, bodySize)
        if (crc != checksum) return false

        header.offset = offset
        header.type = headerBytes[5].toInt() and 0xFF
        header.granulePosition = readInt64Le(headerBytes, 6)
        header.serialNumber = readUInt32Le(headerBytes, 14)
        header.sequenceNumber = readUInt32Le(headerBytes, 18)
        header.checksum = checksum
        header.segmentCount = segmentCount
        header.headerSize = headerSize
        header.bodySize = bodySize
        for (index in 0 until segmentCount) {
            header.laces[index] = lacesBytes[index].toInt() and 0xFF
        }
        return true
    }

    /**
     * 在 [from, limit) 内寻找下一页合法页并加载到 [header] / [body]。
     * [serialNumber] 非空时只接受该逻辑流，其他逻辑流的页整页跳过。
     */
    fun findNextPage(from: Long, limit: Long, serialNumber: Long? = null): Boolean {
        val bound = minOf(limit, source.size)
        var cursor = from.coerceAtLeast(0L)
        while (cursor < bound) {
            if (loadPageAt(cursor)) {
                if (serialNumber == null || header.serialNumber == serialNumber) return true
                cursor = header.pageEnd
                continue
            }
            val magic = findMagicForward(cursor + 1L, bound)
            if (magic < 0L) return false
            cursor = magic
        }
        return false
    }

    /**
     * 在 [minOffset, before) 内反向寻找最后一个合法页并加载。
     * 页尾必须不越过 [before]，用于跳过尾部截断页后再读取真正的末页。
     */
    fun findPreviousPage(before: Long, minOffset: Long, serialNumber: Long? = null): Boolean {
        var end = minOf(before, source.size)
        if (end - minOffset < 4L) return false
        while (end > minOffset) {
            val start = maxOf(minOffset, end - SCAN_WINDOW_BYTES)
            val length = (end - start).toInt()
            if (length < 4) return false
            reverseBuffer.clear()
            reverseBuffer.limit(length)
            source.readFully(start, reverseBuffer, length)
            var index = length - 4
            while (index >= 0) {
                if (isCapturePattern(reverseBytes, index)) {
                    val candidate = start + index
                    if (loadPageAt(candidate) &&
                        header.pageEnd <= before &&
                        (serialNumber == null || header.serialNumber == serialNumber)
                    ) {
                        return true
                    }
                }
                index--
            }
            if (start <= minOffset) return false
            end = start + 3
        }
        return false
    }

    private fun findMagicForward(from: Long, bound: Long): Long {
        if (from >= bound || from >= source.size) return -1L
        var base = from
        while (base < bound && base + 4L <= source.size) {
            val length = minOf(SCAN_WINDOW_BYTES.toLong(), source.size - base).toInt()
            if (length < 4) return -1L
            scanBuffer.clear()
            scanBuffer.limit(length)
            source.readFully(base, scanBuffer, length)
            var index = 0
            val maxIndex = minOf(length - 4, (bound - base - 1L).toInt())
            while (index <= maxIndex) {
                if (isCapturePattern(scanBytes, index)) return base + index
                index++
            }
            if (base + length >= source.size) return -1L
            base += length - 3
        }
        return -1L
    }

    private fun crcOf(headerBytes: ByteArray, segmentCount: Int, bodySize: Int): Long {
        var crc = 0
        for (index in 0 until OggPageHeader.EMPTY_HEADER_BYTES) {
            val byte = if (index in 22..25) 0 else headerBytes[index].toInt() and 0xFF
            crc = updateCrc(crc, byte)
        }
        for (index in 0 until segmentCount) {
            crc = updateCrc(crc, lacesBytes[index].toInt() and 0xFF)
        }
        for (index in 0 until bodySize) {
            crc = updateCrc(crc, body[index].toInt() and 0xFF)
        }
        return crc.toLong() and 0xFFFFFFFFL
    }

    private fun isCapturePattern(bytes: ByteArray, at: Int): Boolean =
        bytes[at] == 'O'.code.toByte() &&
            bytes[at + 1] == 'g'.code.toByte() &&
            bytes[at + 2] == 'g'.code.toByte() &&
            bytes[at + 3] == 'S'.code.toByte()

    private fun readUInt32Le(bytes: ByteArray, at: Int): Long =
        (bytes[at].toLong() and 0xFF) or
            ((bytes[at + 1].toLong() and 0xFF) shl 8) or
            ((bytes[at + 2].toLong() and 0xFF) shl 16) or
            ((bytes[at + 3].toLong() and 0xFF) shl 24)

    private fun readInt64Le(bytes: ByteArray, at: Int): Long {
        var value = 0L
        for (index in 0 until 8) {
            value = value or ((bytes[at + index].toLong() and 0xFF) shl (index * 8))
        }
        return value
    }

    private companion object {
        const val SCAN_WINDOW_BYTES = 64 * 1024
        const val CRC_POLYNOMIAL = 0x04C11DB7

        val CRC_TABLE = IntArray(256) { initial ->
            var crc = initial shl 24
            repeat(8) {
                crc = if ((crc and 0x80000000.toInt()) != 0) {
                    (crc shl 1) xor CRC_POLYNOMIAL
                } else {
                    crc shl 1
                }
            }
            crc
        }

        fun updateCrc(crc: Int, byte: Int): Int =
            CRC_TABLE[((crc ushr 24) xor byte) and 0xFF] xor (crc shl 8)
    }
}
