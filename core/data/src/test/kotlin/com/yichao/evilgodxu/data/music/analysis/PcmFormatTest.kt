package com.yichao.evilgodxu.data.music.analysis

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

/** 小端 PCM 视图下的样本解释 */
class PcmFormatTest {

    private fun littleEndian(size: Int): ByteBuffer =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    @Test
    fun `浮点样本按小端读回原值`() {
        val view = littleEndian(8).apply {
            putFloat(-0.25f)
            putFloat(0.75f)
        }
        assertEquals(-0.25f, PcmFormat.read(view, 0, PcmFormat.ENCODING_FLOAT), 0f)
        assertEquals(0.75f, PcmFormat.read(view, 4, PcmFormat.ENCODING_FLOAT), 0f)
    }

    @Test
    fun `十六位整型按满量程归一`() {
        val view = littleEndian(4).apply {
            putShort(0x4000.toShort())
            putShort((-32768).toShort())
        }
        assertEquals(0.5f, PcmFormat.read(view, 0, PcmFormat.ENCODING_16BIT), 0f)
        assertEquals(-1f, PcmFormat.read(view, 2, PcmFormat.ENCODING_16BIT), 0f)
    }

    @Test
    fun `二十四位打包按符号位扩展`() {
        val view = littleEndian(6).apply {
            // 0x400000：半幅正
            put(byteArrayOf(0x00, 0x00, 0x40))
            // 0x800000：满幅负
            put(byteArrayOf(0x00, 0x00, 0x80.toByte()))
        }
        assertEquals(0.5f, PcmFormat.read(view, 0, PcmFormat.ENCODING_24BIT_PACKED), 0f)
        assertEquals(-1f, PcmFormat.read(view, 3, PcmFormat.ENCODING_24BIT_PACKED), 0f)
    }

    @Test
    fun `三十二位整型按满量程归一`() {
        val view = littleEndian(8).apply {
            putInt(0x40000000)
            putInt(Int.MIN_VALUE)
        }
        assertEquals(0.5f, PcmFormat.read(view, 0, PcmFormat.ENCODING_32BIT), 0f)
        assertEquals(-1f, PcmFormat.read(view, 4, PcmFormat.ENCODING_32BIT), 0f)
    }

    @Test
    fun `八位无符号按零点偏移归一`() {
        val view = littleEndian(2).apply {
            put(0x40.toByte())
            put(0x00.toByte())
        }
        assertEquals(-0.5f, PcmFormat.read(view, 0, PcmFormat.ENCODING_8BIT), 0f)
        assertEquals(-1f, PcmFormat.read(view, 1, PcmFormat.ENCODING_8BIT), 0f)
    }
}
