package com.yichao.evilgodxu.data.music.playback.container.amr

import java.io.ByteArrayOutputStream

/** 合成 AMR-NB / AMR-WB 裸流：文件签名、TOC 帧头与按模式表定长的帧体 */
internal object AmrFixtures {

    val NB_SIGNATURE: ByteArray = "#!AMR\n".toByteArray(Charsets.US_ASCII)
    val WB_SIGNATURE: ByteArray = "#!AMR-WB\n".toByteArray(Charsets.US_ASCII)

    private val NB_FRAME_BYTES = intArrayOf(
        13, 14, 16, 18, 20, 21, 27, 32,
        6, 7, 6, 6,
        1, 1, 1, 1,
    )
    private val WB_FRAME_BYTES = intArrayOf(
        18, 24, 33, 37, 41, 47, 51, 59, 61, 6,
        1, 1, 1, 1, 1, 1,
    )

    fun frameSize(wideBand: Boolean, frameType: Int): Int =
        (if (wideBand) WB_FRAME_BYTES else NB_FRAME_BYTES)[frameType]

    /** TOC 头：bit7/bit1/bit0 固定为 0，bit6..3 为帧类型，bit2 为质量位 */
    fun toc(frameType: Int, qualityGood: Boolean = true): Byte =
        (((frameType and 0x0F) shl 3) or (if (qualityGood) 0x04 else 0x00)).toByte()

    fun frame(wideBand: Boolean, frameType: Int, seed: Int = 0): ByteArray {
        val size = frameSize(wideBand, frameType)
        val bytes = ByteArray(size)
        bytes[0] = toc(frameType)
        for (index in 1 until size) {
            bytes[index] = ((index * 13 + seed * 29 + 7) % 251).toByte()
        }
        return bytes
    }

    fun frames(
        wideBand: Boolean,
        frameTypes: List<Int>,
        seedBase: Int = 0,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        frameTypes.forEachIndexed { index, type ->
            out.write(frame(wideBand, type, seedBase + index))
        }
        return out.toByteArray()
    }

    fun file(
        wideBand: Boolean,
        frameTypes: List<Int>,
        seedBase: Int = 0,
    ): ByteArray = concat(
        if (wideBand) WB_SIGNATURE else NB_SIGNATURE,
        frames(wideBand, frameTypes, seedBase),
    )

    /** 等长帧序列 [count] 个相同帧类型 */
    fun uniformFile(wideBand: Boolean, frameType: Int, count: Int): ByteArray =
        file(wideBand, List(count) { frameType })

    fun concat(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        chunks.forEach(out::write)
        return out.toByteArray()
    }
}