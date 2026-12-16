package com.yichao.evilgodxu.data.music.playback.container.aac

import java.io.ByteArrayOutputStream

/** 合成 ADTS 帧与 ID3v2 前缀，覆盖头字段组合、CRC 与多原始数据块 */
internal object AdtsFixtures {

    fun payload(size: Int, seed: Int = 0): ByteArray =
        ByteArray(size) { index -> ((index * 7 + seed * 31 + 3) % 251).toByte() }

    fun frame(
        payload: ByteArray,
        profile: Int = 1,
        samplingFrequencyIndex: Int = 4,
        channelConfiguration: Int = 2,
        mpeg2: Boolean = false,
        hasCrc: Boolean = false,
        rawDataBlocks: Int = 0,
    ): ByteArray {
        val headerSize = if (hasCrc) 9 else 7
        val frameLength = headerSize + payload.size
        val bytes = ByteArray(frameLength)
        bytes[0] = 0xFF.toByte()
        bytes[1] = (0xF0 or
            (if (mpeg2) 0x08 else 0) or
            (if (hasCrc) 0 else 0x01)).toByte()
        bytes[2] = (((profile and 0x3) shl 6) or
            ((samplingFrequencyIndex and 0xF) shl 2) or
            ((channelConfiguration ushr 2) and 0x1)).toByte()
        bytes[3] = (((channelConfiguration and 0x3) shl 6) or
            ((frameLength ushr 11) and 0x3)).toByte()
        bytes[4] = ((frameLength ushr 3) and 0xFF).toByte()
        bytes[5] = (((frameLength and 0x7) shl 5) or 0x1F).toByte()
        bytes[6] = (0xFC or (rawDataBlocks and 0x3)).toByte()
        payload.copyInto(bytes, headerSize)
        return bytes
    }

    fun frames(
        count: Int,
        payloadSize: Int = 200,
        seedBase: Int = 0,
        profile: Int = 1,
        samplingFrequencyIndex: Int = 4,
        channelConfiguration: Int = 2,
        mpeg2: Boolean = false,
        hasCrc: Boolean = false,
        rawDataBlocks: Int = 0,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        repeat(count) { index ->
            out.write(
                frame(
                    payload = payload(payloadSize, seedBase + index),
                    profile = profile,
                    samplingFrequencyIndex = samplingFrequencyIndex,
                    channelConfiguration = channelConfiguration,
                    mpeg2 = mpeg2,
                    hasCrc = hasCrc,
                    rawDataBlocks = rawDataBlocks,
                ),
            )
        }
        return out.toByteArray()
    }

    fun concat(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        chunks.forEach(out::write)
        return out.toByteArray()
    }

    fun id3v2(versionMajor: Int = 4, payloadSize: Int = 16, flags: Int = 0): ByteArray {
        val footer = versionMajor >= 4 && (flags and 0x10) != 0
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(Charsets.ISO_8859_1))
        out.write(versionMajor)
        out.write(0)
        out.write(flags)
        out.write((payloadSize shr 21) and 0x7F)
        out.write((payloadSize shr 14) and 0x7F)
        out.write((payloadSize shr 7) and 0x7F)
        out.write(payloadSize and 0x7F)
        out.write(ByteArray(payloadSize) { 0x44 })
        if (footer) out.write(ByteArray(10) { 0x33 })
        return out.toByteArray()
    }
}
