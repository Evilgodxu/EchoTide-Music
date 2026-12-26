package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.ogg.OggPageHeader
import java.io.ByteArrayOutputStream

/** 合成 Ogg 页与 Opus 头/包，页 CRC 按规范生成，覆盖页内多包、跨页续包与坏页恢复 */
internal object OggFixtures {

    fun page(
        serial: Long,
        sequence: Long,
        type: Int = 0,
        granule: Long = -1L,
        packets: List<ByteArray>,
    ): ByteArray {
        val laces = ByteArrayOutputStream()
        val body = ByteArrayOutputStream()
        for (packet in packets) {
            body.write(packet)
            var offset = 0
            var chunk: Int
            do {
                chunk = minOf(255, packet.size - offset)
                laces.write(chunk)
                offset += chunk
            } while (chunk == 255)
        }
        return rawPage(serial, sequence, type, granule, laces.toByteArray(), body.toByteArray())
    }

    fun rawPage(
        serial: Long,
        sequence: Long,
        type: Int,
        granule: Long,
        laces: ByteArray,
        body: ByteArray,
    ): ByteArray {
        require(laces.size <= OggPageHeader.MAX_SEGMENT_COUNT) { "段表超长" }
        require(body.size <= OggPageHeader.MAX_PAGE_BODY_BYTES) { "页载荷超长" }
        val bytes = ByteArray(OggPageHeader.EMPTY_HEADER_BYTES + laces.size + body.size)
        writeCapture(bytes)
        bytes[4] = 0
        bytes[5] = type.toByte()
        writeLongLe(bytes, 6, granule)
        writeUInt32Le(bytes, 14, serial)
        writeUInt32Le(bytes, 18, sequence)
        writeUInt32Le(bytes, 22, 0L)
        bytes[26] = laces.size.toByte()
        laces.copyInto(bytes, OggPageHeader.EMPTY_HEADER_BYTES)
        body.copyInto(bytes, OggPageHeader.EMPTY_HEADER_BYTES + laces.size)
        val checksum = crc(bytes)
        writeUInt32Le(bytes, 22, checksum)
        return bytes
    }

    fun crc(bytes: ByteArray): Long {
        var crc = 0
        for (element in bytes) {
            crc = (CRC_TABLE[((crc ushr 24) xor (element.toInt() and 0xFF)) and 0xFF] xor (crc shl 8))
        }
        return crc.toLong() and 0xFFFFFFFFL
    }

    fun concat(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        chunks.forEach(out::write)
        return out.toByteArray()
    }

    fun id3v2(payloadSize: Int = 16): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(Charsets.ISO_8859_1))
        out.write(4)
        out.write(0)
        out.write(0)
        out.write((payloadSize shr 21) and 0x7F)
        out.write((payloadSize shr 14) and 0x7F)
        out.write((payloadSize shr 7) and 0x7F)
        out.write(payloadSize and 0x7F)
        out.write(ByteArray(payloadSize) { 0x4D })
        return out.toByteArray()
    }

    fun opusHead(
        channels: Int = 2,
        preSkip: Int = 312,
        inputSampleRate: Long = 48_000,
        outputGain: Int = 0,
        mappingFamily: Int = 0,
        streamCount: Int = 1,
        coupledCount: Int = channels - 1,
        mapping: List<Int> = emptyList(),
    ): ByteArray {
        val extra = if (mappingFamily == 0) 0 else 2 + channels
        val bytes = ByteArray(19 + extra)
        "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(bytes)
        bytes[8] = 1
        bytes[9] = channels.toByte()
        bytes[10] = (preSkip and 0xFF).toByte()
        bytes[11] = ((preSkip ushr 8) and 0xFF).toByte()
        writeUInt32Le(bytes, 12, inputSampleRate)
        bytes[16] = (outputGain and 0xFF).toByte()
        bytes[17] = ((outputGain ushr 8) and 0xFF).toByte()
        bytes[18] = mappingFamily.toByte()
        if (mappingFamily != 0) {
            bytes[19] = streamCount.toByte()
            bytes[20] = coupledCount.toByte()
            mapping.forEachIndexed { index, value ->
                bytes[21 + index] = value.toByte()
            }
        }
        return bytes
    }

    fun opusTags(vendor: String = "test"): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("OpusTags".toByteArray(Charsets.US_ASCII))
        val vendorBytes = vendor.toByteArray(Charsets.UTF_8)
        writeUInt32Le(out, vendorBytes.size.toLong())
        out.write(vendorBytes)
        writeUInt32Le(out, 0L)
        return out.toByteArray()
    }

    /** 20 ms 单帧 Opus 包（TOC config 19） */
    fun opusPacket(payloadSize: Int = 32, seed: Int = 0, toc: Int = 0x98): ByteArray =
        ByteArray(payloadSize) { index ->
            if (index == 0) toc.toByte() else ((index * 7 + seed * 31 + 3) % 251).toByte()
        }

    fun opusPacketWithCode(toc: Int, secondByte: Int = 0, payloadSize: Int = 40, seed: Int = 0): ByteArray =
        ByteArray(payloadSize) { index ->
            when (index) {
                0 -> toc.toByte()
                1 -> secondByte.toByte()
                else -> ((index * 13 + seed * 17 + 5) % 251).toByte()
            }
        }

    fun oggFlacMappingHeader(
        sampleRate: Int = 48_000,
        channels: Int = 2,
        bitsPerSample: Int = 16,
        minBlockSize: Int = 192,
        maxBlockSize: Int = 2_304,
        totalSamples: Long = 0L,
    ): ByteArray {
        val bytes = ByteArray(51)
        bytes[0] = 0x7F
        "FLAC".toByteArray(Charsets.US_ASCII).copyInto(bytes, 1)
        bytes[5] = 1
        bytes[6] = 0
        bytes[7] = 0
        bytes[8] = 2
        "fLaC".toByteArray(Charsets.US_ASCII).copyInto(bytes, 9)
        bytes[13] = 0
        bytes[14] = 0
        bytes[15] = 0
        bytes[16] = 34
        writeU16Be(bytes, 17, minBlockSize)
        writeU16Be(bytes, 19, maxBlockSize)
        val packed = (sampleRate.toLong() shl 44) or
            ((channels - 1).toLong() shl 41) or
            ((bitsPerSample - 1).toLong() shl 36) or
            (totalSamples and 0xFFFFFFFFFL)
        for (index in 0 until 8) {
            bytes[27 + index] = ((packed ushr ((7 - index) * 8)) and 0xFF).toByte()
        }
        return bytes
    }

    fun oggFlacMetadataPacket(
        type: Int = 4,
        body: ByteArray = ByteArray(8) { it.toByte() },
        last: Boolean = true,
    ): ByteArray {
        val packet = ByteArray(4 + body.size)
        packet[0] = ((if (last) 0x80 else 0) or (type and 0x7F)).toByte()
        packet[1] = ((body.size ushr 16) and 0xFF).toByte()
        packet[2] = ((body.size ushr 8) and 0xFF).toByte()
        packet[3] = (body.size and 0xFF).toByte()
        body.copyInto(packet, 4)
        return packet
    }

    fun flacFrame(
        blockSizeKey: Int,
        blockSize: Int,
        payloadSize: Int = 24,
        seed: Int = 0,
    ): ByteArray {
        val utf8Bytes = if (blockSizeKey == 6 || blockSizeKey == 7) 1 else 0
        val extraBytes = when (blockSizeKey) {
            6 -> 1
            7 -> 2
            else -> 0
        }
        val headerBytes = 4 + utf8Bytes + extraBytes
        val frame = ByteArray(headerBytes + payloadSize)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xF8.toByte()
        frame[2] = (blockSizeKey shl 4).toByte()
        frame[3] = 0x02
        if (utf8Bytes > 0) frame[4] = 0
        when (blockSizeKey) {
            6 -> frame[5] = (blockSize - 1).toByte()
            7 -> {
                val value = blockSize - 1
                frame[5] = ((value ushr 8) and 0xFF).toByte()
                frame[6] = (value and 0xFF).toByte()
            }
        }
        for (index in headerBytes until frame.size) {
            frame[index] = ((index * 11 + seed * 29 + 7) % 251).toByte()
        }
        return frame
    }

    private fun writeUInt32Le(out: ByteArrayOutputStream, value: Long) {
        out.write((value and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 24) and 0xFF).toInt())
    }

    private fun writeCapture(bytes: ByteArray) {
        bytes[0] = 'O'.code.toByte()
        bytes[1] = 'g'.code.toByte()
        bytes[2] = 'g'.code.toByte()
        bytes[3] = 'S'.code.toByte()
    }

    private fun writeU16Be(bytes: ByteArray, at: Int, value: Int) {
        bytes[at] = ((value ushr 8) and 0xFF).toByte()
        bytes[at + 1] = (value and 0xFF).toByte()
    }

    private fun writeLongLe(bytes: ByteArray, at: Int, value: Long) {
        for (index in 0 until 8) {
            bytes[at + index] = ((value ushr (index * 8)) and 0xFF).toByte()
        }
    }

    private fun writeUInt32Le(bytes: ByteArray, at: Int, value: Long) {
        for (index in 0 until 4) {
            bytes[at + index] = ((value ushr (index * 8)) and 0xFF).toByte()
        }
    }

    private val CRC_TABLE = IntArray(256) { initial ->
        var crc = initial shl 24
        repeat(8) {
            crc = if ((crc and 0x80000000.toInt()) != 0) {
                (crc shl 1) xor 0x04C11DB7
            } else {
                crc shl 1
            }
        }
        crc
    }
}