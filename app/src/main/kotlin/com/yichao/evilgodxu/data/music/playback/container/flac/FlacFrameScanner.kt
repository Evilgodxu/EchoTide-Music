package com.yichao.evilgodxu.data.music.playback.container.flac

import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.readFully
import java.nio.ByteBuffer

/** 一帧 FLAC 头的解析结果；实例在解复用器内复用，避免逐帧分配 */
internal class FlacFrameHeader {
    var blockSizeSamples: Int = 0
    var firstSampleNumber: Long = 0L
    var headerLength: Int = 0
}

/**
 * FLAC 帧头扫描与校验。
 *
 * 在复用窗口内检索同步码并按 RFC 9639 校验块长、采样率、声道、位深与 CRC-8，
 * 同时检查首个子帧头以排除载荷内的伪同步码。稳态不按候选或帧分配对象。
 */
internal class FlacFrameScanner(
    private val source: RandomAccessSource,
    private val format: FlacStreamFormat,
    private val expectedStartMarker: Int,
) {

    private val windowBytes = ByteArray(SCAN_WINDOW_BYTES + MAX_HEADER_WITH_SUBFRAME)
    private val windowBuffer = ByteBuffer.wrap(windowBytes)
    private val headerBytes = ByteArray(MAX_HEADER_WITH_SUBFRAME)
    private val headerBuffer = ByteBuffer.wrap(headerBytes)

    /** 读取 [offset] 处的帧头到 [header]；不是有效帧头返回 false */
    fun readHeaderAt(offset: Long, header: FlacFrameHeader): Boolean {
        if (offset < 0L || offset >= source.size) return false
        val available = minOf(headerBytes.size.toLong(), source.size - offset).toInt()
        headerBuffer.clear()
        headerBuffer.limit(available)
        source.readFully(offset, headerBuffer, available)
        return parseHeader(headerBytes, 0, available, header)
    }

    /**
     * 在 [from, limit) 内寻找下一个有效帧头，起始偏移不能早于 [from]。
     * 找到时返回帧起始偏移并填充 [header]，否则返回 -1。
     */
    fun findNext(from: Long, limit: Long, header: FlacFrameHeader): Long {
        val bound = minOf(limit, source.size)
        var chunkBase = from
        while (chunkBase < bound) {
            val windowLength = minOf(windowBytes.size.toLong(), source.size - chunkBase).toInt()
            if (windowLength <= 0) return -1L
            windowBuffer.clear()
            windowBuffer.limit(windowLength)
            source.readFully(chunkBase, windowBuffer, windowLength)
            val scanLength = minOf(bound - chunkBase, SCAN_WINDOW_BYTES.toLong()).toInt()
            var index = 0
            while (index < scanLength) {
                if ((windowBytes[index].toInt() and 0xFF) == 0xFF &&
                    index + 1 < windowLength &&
                    (windowBytes[index + 1].toInt() and 0xFE) == 0xF8
                ) {
                    if (parseHeader(windowBytes, index, windowLength - index, header)) {
                        return chunkBase + index
                    }
                }
                index++
            }
            chunkBase += scanLength
        }
        return -1L
    }

    private fun parseHeader(
        bytes: ByteArray,
        offset: Int,
        available: Int,
        header: FlacFrameHeader,
    ): Boolean {
        if (available < MIN_FRAME_HEADER_BYTES) return false
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        val startMarker = (b0 shl 8) or b1
        if (startMarker != expectedStartMarker) return false
        val blockingVariable = (b1 and 1) == 1
        val b2 = bytes[offset + 2].toInt() and 0xFF
        val b3 = bytes[offset + 3].toInt() and 0xFF
        val blockSizeKey = (b2 ushr 4) and 0xF
        val sampleRateKey = b2 and 0xF
        val channelAssignmentKey = (b3 ushr 4) and 0xF
        val bitsPerSampleKey = (b3 ushr 1) and 0x7
        if ((b3 and 1) != 0) return false
        val channelValid = if (channelAssignmentKey <= 7) {
            channelAssignmentKey == format.channelCount - 1
        } else {
            channelAssignmentKey in 8..10 && format.channelCount == 2
        }
        if (!channelValid) return false
        if (bitsPerSampleKey != 0 && bitsPerSampleKey != bitsPerSampleLookupKey(format.bitsPerSample)) {
            return false
        }

        var position = 4
        val first = bytes[offset + position].toInt() and 0xFF
        var utf8Length = 0
        var codedNumber = first.toLong()
        for (bit in 7 downTo 0) {
            if ((first and (1 shl bit)) == 0) {
                if (bit < 6) {
                    utf8Length = 7 - bit
                    codedNumber = (first and ((1 shl bit) - 1)).toLong()
                } else if (bit == 7) {
                    utf8Length = 1
                }
                break
            }
        }
        if (utf8Length == 0 || position + utf8Length > available) return false
        for (index in 1 until utf8Length) {
            val continuation = bytes[offset + position + index].toInt() and 0xFF
            if ((continuation and 0xC0) != 0x80) return false
            codedNumber = (codedNumber shl 6) or (continuation and 0x3F).toLong()
        }
        // RFC 9639 9.1.5：编码需为最短形式；固定块帧号最多 6 字节（31 位），变长流样本号最多 7 字节（36 位）
        if (codedNumberLength(codedNumber) != utf8Length) return false
        if (!blockingVariable && (utf8Length > 6 || codedNumber > MAX_FRAME_NUMBER)) return false
        if (codedNumber > MAX_CODED_NUMBER) return false
        position += utf8Length
        val firstSampleNumber =
            if (blockingVariable) codedNumber else codedNumber * format.maxBlockSize.toLong()
        if (firstSampleNumber < 0L) return false
        if (format.totalSamples > 0L && firstSampleNumber >= format.totalSamples) return false

        val blockSizeSamples = when (blockSizeKey) {
            0 -> return false
            1 -> 192
            2 -> 576
            3 -> 1152
            4 -> 2304
            5 -> 4608
            6 -> {
                if (position >= available) return false
                val value = (bytes[offset + position].toInt() and 0xFF) + 1
                position++
                value
            }
            7 -> {
                if (position + 2 > available) return false
                val value = (((bytes[offset + position].toInt() and 0xFF) shl 8) or
                    (bytes[offset + position + 1].toInt() and 0xFF)) + 1
                position += 2
                value
            }
            in 8..15 -> 256 shl (blockSizeKey - 8)
            else -> return false
        }
        if (blockSizeSamples > format.maxBlockSize) return false
        val frameEndSample = firstSampleNumber + blockSizeSamples
        if (format.totalSamples > 0L && frameEndSample > format.totalSamples) return false
        val maybeLastBlock = format.totalSamples == 0L || frameEndSample == format.totalSamples
        if (!maybeLastBlock && blockSizeSamples < format.minBlockSize) return false

        val sampleRateValid = when (sampleRateKey) {
            0 -> true
            in 1..11 -> sampleRateKey == sampleRateLookupKey(format.sampleRate)
            12 -> {
                if (position >= available) return false
                val value = (bytes[offset + position].toInt() and 0xFF) * 1_000
                position++
                value == format.sampleRate
            }
            13 -> {
                if (position + 2 > available) return false
                val value = readU16be(bytes, offset + position)
                position += 2
                value == format.sampleRate
            }
            14 -> {
                if (position + 2 > available) return false
                val value = readU16be(bytes, offset + position) * 10
                position += 2
                value == format.sampleRate
            }
            else -> false
        }
        if (!sampleRateValid) return false

        if (position >= available) return false
        val crc = bytes[offset + position].toInt() and 0xFF
        if (crc != crc8(bytes, offset, offset + position)) return false
        position++
        if (position < available) {
            val subframeHeader = bytes[offset + position].toInt() and 0xFF
            if ((subframeHeader and 0x80) != 0) return false
            val subframeType = (subframeHeader and 0x7E) ushr 1
            if (subframeType in 2..7 || subframeType in 13..31) return false
        }
        header.blockSizeSamples = blockSizeSamples
        header.firstSampleNumber = firstSampleNumber
        header.headerLength = position
        return true
    }

    companion object {
        const val MIN_FRAME_HEADER_BYTES = 6
        private const val MAX_FRAME_HEADER_BYTES = 16
        private const val MAX_HEADER_WITH_SUBFRAME = MAX_FRAME_HEADER_BYTES + 1
        private const val SCAN_WINDOW_BYTES = 64 * 1024
        private const val MAX_FRAME_NUMBER = 0x7FFFFFFFL
        private const val MAX_CODED_NUMBER = 0xFFFFFFFFFL

        private fun codedNumberLength(value: Long): Int = when {
            value <= 0x7FL -> 1
            value <= 0x7FFL -> 2
            value <= 0xFFFFL -> 3
            value <= 0x1FFFFFL -> 4
            value <= 0x3FFFFFFL -> 5
            value <= 0x7FFFFFFFL -> 6
            value <= 0xFFFFFFFFFL -> 7
            else -> -1
        }

        private val CRC8_TABLE = IntArray(256) { initial ->
            var crc = initial
            repeat(8) {
                crc = if ((crc and 0x80) != 0) {
                    ((crc shl 1) xor 0x07) and 0xFF
                } else {
                    (crc shl 1) and 0xFF
                }
            }
            crc
        }

        private fun crc8(bytes: ByteArray, from: Int, until: Int): Int {
            var crc = 0
            for (index in from until until) {
                crc = CRC8_TABLE[crc xor (bytes[index].toInt() and 0xFF)]
            }
            return crc
        }

        private fun readU16be(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

        private fun sampleRateLookupKey(sampleRate: Int): Int = when (sampleRate) {
            88_200 -> 1
            176_400 -> 2
            192_000 -> 3
            8_000 -> 4
            16_000 -> 5
            22_050 -> 6
            24_000 -> 7
            32_000 -> 8
            44_100 -> 9
            48_000 -> 10
            96_000 -> 11
            else -> -1
        }

        private fun bitsPerSampleLookupKey(bitsPerSample: Int): Int = when (bitsPerSample) {
            8 -> 1
            12 -> 2
            16 -> 4
            20 -> 5
            24 -> 6
            32 -> 7
            else -> -1
        }
    }
}
