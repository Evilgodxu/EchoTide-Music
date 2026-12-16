package com.yichao.evilgodxu.data.music.playback.container.mp3

import java.io.ByteArrayOutputStream

/** 构造最小合法 MPEG 音频帧；载荷零填充避免伪同步 */
internal object Mp3Fixtures {
    val MPEG1_L3_128_44100_STEREO = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
    const val FRAME_SIZE_128_44100 = 417

    fun frame(header: ByteArray = MPEG1_L3_128_44100_STEREO): ByteArray =
        frameWithPayload(header, ByteArray(FRAME_SIZE_128_44100 - header.size))

    fun frameWithPayload(header: ByteArray, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(header)
        out.write(payload)
        return out.toByteArray()
    }

    fun id3v2(versionMajor: Int = 4, payloadSize: Int = 16): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(Charsets.ISO_8859_1))
        out.write(versionMajor)
        out.write(0)
        out.write(0)
        out.write((payloadSize shr 21) and 0x7F)
        out.write((payloadSize shr 14) and 0x7F)
        out.write((payloadSize shr 7) and 0x7F)
        out.write(payloadSize and 0x7F)
        out.write(ByteArray(payloadSize) { 0x44 })
        return out.toByteArray()
    }

    fun xingFrame(
        tag: String = "Xing",
        frameCount: Long,
        dataSize: Long,
        tableOfContents: LongArray?,
        encoderDelay: Int? = null,
        encoderPadding: Int? = null,
        frame: ByteArray = frame(MPEG1_L3_128_44100_STEREO),
    ): ByteArray {
        val result = frame.copyOf()
        val xingBase = 36
        tag.toByteArray(Charsets.ISO_8859_1).copyInto(result, xingBase)
        var position = xingBase + 4
        var flags = FLAG_FRAMES or FLAG_BYTES
        if (tableOfContents != null) flags = flags or FLAG_TOC
        writeU32be(result, position, flags.toLong())
        position += 4
        writeU32be(result, position, frameCount)
        position += 4
        writeU32be(result, position, dataSize)
        position += 4
        if (tableOfContents != null) {
            for (index in tableOfContents.indices) {
                result[position + index] = (tableOfContents[index] and 0xFF).toByte()
            }
            position += 100
        }
        if (encoderDelay != null && encoderPadding != null) {
            val word = ((encoderDelay and 0xFFF) shl 12) or (encoderPadding and 0xFFF)
            writeU24be(result, position + 21, word)
        }
        return result
    }

    fun vbriFrame(
        bytes: Long,
        frameCount: Long,
        scales: List<Long>,
        scale: Int = 1,
        entrySize: Int = 2,
        frame: ByteArray = frame(MPEG1_L3_128_44100_STEREO),
    ): ByteArray {
        val result = frame.copyOf()
        "VBRI".toByteArray(Charsets.ISO_8859_1).copyInto(result, 36)
        writeU32be(result, 46, bytes)
        writeU32be(result, 50, frameCount)
        writeU16be(result, 54, scales.size)
        writeU16be(result, 56, scale)
        writeU16be(result, 58, entrySize)
        writeU16be(result, 60, 0)
        var position = 62
        for (value in scales) {
            when (entrySize) {
                1 -> result[position] = (value and 0xFF).toByte()
                2 -> writeU16be(result, position, value.toInt())
                3 -> writeU24be(result, position, value.toInt())
                4 -> writeU32be(result, position, value)
                else -> error("unsupported entrySize $entrySize")
            }
            position += entrySize
        }
        return result
    }

    fun concat(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        chunks.forEach(out::write)
        return out.toByteArray()
    }

    fun repeatFrames(count: Int, frame: ByteArray = frame()): ByteArray {
        val out = ByteArrayOutputStream()
        repeat(count) { out.write(frame) }
        return out.toByteArray()
    }

    private fun writeU16be(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }

    private fun writeU24be(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 16).toByte()
        bytes[offset + 1] = (value ushr 8).toByte()
        bytes[offset + 2] = value.toByte()
    }

    private fun writeU32be(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private const val FLAG_FRAMES = 0x01
    private const val FLAG_BYTES = 0x02
    private const val FLAG_TOC = 0x04
}
