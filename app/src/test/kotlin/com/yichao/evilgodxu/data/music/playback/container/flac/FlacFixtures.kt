package com.yichao.evilgodxu.data.music.playback.container.flac

import java.io.ByteArrayOutputStream

/** 构造最小合法 FLAC 容器字节，帧载荷用零填充避免引入伪同步码 */
internal object FlacFixtures {

    fun file(vararg metadataBlocks: ByteArray, frames: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.ISO_8859_1))
        metadataBlocks.forEach(out::write)
        out.write(frames)
        return out.toByteArray()
    }

    fun metadataBlock(type: Int, body: ByteArray, last: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((if (last) 0x80 else 0) or (type and 0x7F))
        val length = body.size
        out.write((length shr 16) and 0xFF)
        out.write((length shr 8) and 0xFF)
        out.write(length and 0xFF)
        out.write(body)
        return out.toByteArray()
    }

    fun streamInfo(
        sampleRate: Int = 1_000,
        channels: Int = 1,
        bitsPerSample: Int = 16,
        minBlockSize: Int = 16,
        maxBlockSize: Int = 16,
        minFrameSize: Int = 0,
        maxFrameSize: Int = 0,
        totalSamples: Long = 48,
    ): ByteArray {
        val out = ByteArray(34)
        writeU16(out, 0, minBlockSize)
        writeU16(out, 2, maxBlockSize)
        writeU24(out, 4, minFrameSize)
        writeU24(out, 7, maxFrameSize)
        val packed = (sampleRate.toLong() shl 44) or
            ((channels - 1).toLong() shl 41) or
            ((bitsPerSample - 1).toLong() shl 36) or
            (totalSamples and 0xFFFFFFFFFL)
        writeU64(out, 10, packed)
        return out
    }

    fun seekTable(
        points: List<Pair<Long, Long>>,
        placeholders: Int = 0,
        samplesPerPoint: Int = 16,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val total = points.size + placeholders
        for (index in 0 until total) {
            val point = points.getOrNull(index)
            if (point == null) {
                repeat(8) { out.write(0xFF) }
                out.write(ByteArray(10))
            } else {
                writeLong(out, point.first)
                writeLong(out, point.second)
                out.write((samplesPerPoint shr 8) and 0xFF)
                out.write(samplesPerPoint and 0xFF)
            }
        }
        return out.toByteArray()
    }

    fun frame(
        blockingVariable: Boolean = false,
        codedNumber: Long = 0,
        blockSizeKey: Int = 6,
        blockSizeExtra: ByteArray = byteArrayOf(15),
        sampleRateKey: Int = 0,
        sampleRateExtra: ByteArray = ByteArray(0),
        channelAssignment: Int = 0,
        bitsPerSampleKey: Int = 0,
        payloadSize: Int = 8,
        payload: ByteArray? = null,
    ): ByteArray {
        val header = frameHeader(
            blockingVariable = blockingVariable,
            codedNumber = codedNumber,
            blockSizeKey = blockSizeKey,
            blockSizeExtra = blockSizeExtra,
            sampleRateKey = sampleRateKey,
            sampleRateExtra = sampleRateExtra,
            channelAssignment = channelAssignment,
            bitsPerSampleKey = bitsPerSampleKey,
        )
        val out = ByteArrayOutputStream()
        out.write(header)
        out.write(0)
        out.write(payload ?: ByteArray(payloadSize))
        return out.toByteArray()
    }

    fun frameHeader(
        blockingVariable: Boolean = false,
        codedNumber: Long = 0,
        blockSizeKey: Int = 6,
        blockSizeExtra: ByteArray = byteArrayOf(15),
        sampleRateKey: Int = 0,
        sampleRateExtra: ByteArray = ByteArray(0),
        channelAssignment: Int = 0,
        bitsPerSampleKey: Int = 0,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0xFF)
        out.write(if (blockingVariable) 0xF9 else 0xF8)
        out.write(((blockSizeKey and 0xF) shl 4) or (sampleRateKey and 0xF))
        out.write(((channelAssignment and 0xF) shl 4) or ((bitsPerSampleKey and 0x7) shl 1))
        out.write(encodeUtf8(codedNumber))
        out.write(blockSizeExtra)
        out.write(sampleRateExtra)
        val body = out.toByteArray()
        out.write(crc8(body))
        return out.toByteArray()
    }

    fun encodeUtf8(value: Long): ByteArray {
        if (value < 0x80) return byteArrayOf(value.toByte())
        var length = 2
        while (length < 7 && value >= (1L shl (7 - length + 6 * (length - 1)))) {
            length++
        }
        val firstPayloadBits = 7 - length
        val bytes = ByteArray(length)
        var remaining = value
        for (index in length - 1 downTo 1) {
            bytes[index] = (0x80 or (remaining and 0x3F).toInt()).toByte()
            remaining = remaining ushr 6
        }
        val prefix = ((1 shl length) - 1) shl (8 - length)
        bytes[0] = (prefix or (remaining and ((1L shl firstPayloadBits) - 1)).toInt()).toByte()
        return bytes
    }

    fun crc8(bytes: ByteArray): Int {
        var crc = 0
        for (byte in bytes) {
            crc = crc xor (byte.toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 0x80) != 0) {
                    ((crc shl 1) xor 0x07) and 0xFF
                } else {
                    (crc shl 1) and 0xFF
                }
            }
        }
        return crc
    }

    private fun writeU16(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value shr 8).toByte()
        out[offset + 1] = value.toByte()
    }

    private fun writeU24(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value shr 16).toByte()
        out[offset + 1] = (value shr 8).toByte()
        out[offset + 2] = value.toByte()
    }

    private fun writeU64(out: ByteArray, offset: Int, value: Long) {
        for (index in 0 until 8) {
            out[offset + index] = (value ushr (56 - 8 * index)).toByte()
        }
    }

    private fun writeLong(out: ByteArrayOutputStream, value: Long) {
        for (index in 0 until 8) {
            out.write((value ushr (56 - 8 * index)).toInt() and 0xFF)
        }
    }
}
