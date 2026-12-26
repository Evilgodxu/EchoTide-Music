package com.yichao.evilgodxu.core.audio.alac

import com.yichao.evilgodxu.core.audio.stream.bitDepth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** magic cookie 解析：容器下发什么就解什么，越界一律判为不支持 */
class AlacSpecificConfigTest {

    private val config = requireNotNull(AlacSpecificConfig.parse(COOKIE)) { "cookie 应能解析" }

    @Test
    fun `magic cookie 解析出编码参数`() {
        assertEquals(4096, config.frameLength)
        assertEquals(24, config.bitDepth)
        assertEquals(40, config.pb)
        assertEquals(10, config.mb)
        assertEquals(14, config.kb)
        assertEquals(2, config.channelCount)
        assertEquals(96000, config.sampleRate)
    }

    @Test
    fun `magic cookie 忽略历史原子封装`() {
        // 跳过 frma/alac 原子头
        val framed = ByteArray(ATOM_HEADER_BYTES * 2) + COOKIE
        writeTag(framed, 0, "frma")
        writeTag(framed, ATOM_HEADER_BYTES, "alac")

        val parsed = requireNotNull(AlacSpecificConfig.parse(framed)) { "带原子包装的 cookie 应能解析" }

        assertEquals(config.sampleRate, parsed.sampleRate)
        assertEquals(config.channelCount, parsed.channelCount)
        assertEquals(config.bitDepth, parsed.bitDepth)
    }

    @Test
    fun `magic cookie 拒绝过大的帧分配`() {
        // 声明超大帧须在解析期按预算拒绝
        val huge = COOKIE.copyOf().also { cookie ->
            cookie[0] = 0x05
            cookie[1] = 0xF5.toByte()
            cookie[2] = 0xE1.toByte()
            cookie[3] = 0x00
        }
        assertNull("超出单帧样本预算的帧长应判为不支持", AlacSpecificConfig.parse(huge))
    }

    @Test
    fun `magic cookie 拒绝不支持的参数`() {
        assertNull("长度不足应判为不支持", AlacSpecificConfig.parse(COOKIE.copyOf(20)))

        assertNull(
            "兼容版本高于实现应判为不支持",
            AlacSpecificConfig.parse(COOKIE.copyOf().also { it[4] = 1 }),
        )
        assertNull(
            "无输出分支的位深应判为不支持",
            AlacSpecificConfig.parse(COOKIE.copyOf().also { it[5] = 28 }),
        )
        assertNull(
            "均值的移位量为 0 应判为不支持",
            AlacSpecificConfig.parse(COOKIE.copyOf().also { it[8] = 0 }),
        )
        assertNull(
            "采样率为 0 应判为不支持",
            AlacSpecificConfig.parse(COOKIE.copyOf().also { for (i in 20..23) it[i] = 0 }),
        )
        assertNull(
            "采样率低到 1 Hz 应判为不支持",
            AlacSpecificConfig.parse(
                COOKIE.copyOf().also {
                    it[20] = 0; it[21] = 0; it[22] = 0; it[23] = 1
                },
            ),
        )
        assertNull(
            "采样率超过 768 kHz 应判为不支持",
            AlacSpecificConfig.parse(
                COOKIE.copyOf().also {
                    it[20] = 0; it[21] = 0x0F; it[22] = 0x42; it[23] = 0x41
                },
            ),
        )
        // 合法高采样率边界 768 kHz
        assertNotNull(
            AlacSpecificConfig.parse(
                COOKIE.copyOf().also {
                    it[20] = 0; it[21] = 0x0B; it[22] = 0xB8.toByte(); it[23] = 0
                },
            ),
        )
        assertNull(
            "声道数超出实现应判为不支持",
            AlacSpecificConfig.parse(COOKIE.copyOf().also { it[9] = 9 }),
        )
    }

    private fun writeTag(target: ByteArray, offset: Int, tag: String) {
        tag.forEachIndexed { index, char ->
            target[offset + ATOM_TAG_OFFSET + index] = char.code.toByte()
        }
    }

    private companion object {
        /** 容器下发的 ALACSpecificConfig */
        val COOKIE = hex("000010000018280a0e0200ff000060040046500000017700")

        /** 原子头长度，与配置跳过的一致 */
        const val ATOM_HEADER_BYTES = 12
        const val ATOM_TAG_OFFSET = 4

        fun hex(text: String): ByteArray =
            ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}