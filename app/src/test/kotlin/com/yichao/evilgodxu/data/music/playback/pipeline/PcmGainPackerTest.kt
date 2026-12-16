package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 写出端增益打包：按块缩放、裁剪零头、复用缓冲 */
class PcmGainPackerTest {

    private fun bytes(vararg values: Int): ByteBuffer =
        ByteBuffer.wrap(ByteArray(values.size) { values[it].toByte() })

    private fun ByteBuffer.readAll(): ByteArray {
        val out = ByteArray(remaining())
        get(out)
        return out
    }

    @Test
    fun `16位整型按线性增益衰减`() {
        val packer = PcmGainPacker()
        // 0.5 与 -0.5 各减半：0x4000→0x2000，0xC000→0xE000
        val source = bytes(0x00, 0x40, 0x00, 0xC0)
        val packed = packer.pack(source, PcmEncoding.INT16, channelCount = 2, gain = 0.5f)
        assertArrayEquals(byteArrayOf(0x00, 0x20, 0x00, 0xE0.toByte()), packed.readAll())
        assertEquals(0, source.remaining())
    }

    @Test
    fun `增益放大越界时饱和到满幅`() {
        val packer = PcmGainPacker()
        val source = bytes(0x00, 0x40, 0x00, 0xC0)
        val packed = packer.pack(source, PcmEncoding.INT16, channelCount = 1, gain = 2f)
        // 0x4000×2 超过满幅取 0x7FFF；-0.5×2 恰为 -1.0 取 0x8000
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0x7F, 0x00, 0x80.toByte()), packed.readAll())
    }

    @Test
    fun `满幅增益不做数值改动`() {
        val packer = PcmGainPacker()
        val original = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66)
        val packed = packer.pack(bytes(*original.map { it.toInt() and 0xFF }.toIntArray()), PcmEncoding.INT24, 2, 1f)
        assertArrayEquals(original, packed.readAll())
    }

    @Test
    fun `同编码统一增益整块原样拷贝且不交出源缓冲`() {
        val packer = PcmGainPacker()
        val original = byteArrayOf(0x00, 0x00, 0x40.toByte(), 0x00, 0x00, 0xC0.toByte(), 0x7F, 0x01)
        val source = ByteBuffer.wrap(original.copyOf())

        val packed = packer.pack(source, PcmEncoding.INT24, 2, 1f)

        assertTrue(packed !== source)
        assertArrayEquals(original.copyOf(6), packed.readAll())
        assertEquals(0, source.remaining())
    }

    @Test
    fun `浮点样本按增益缩放`() {
        val packer = PcmGainPacker()
        val source = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0.5f).putFloat(-0.25f)
            .also { it.flip() }
        val packed = packer.pack(source, PcmEncoding.FLOAT, channelCount = 1, gain = 0.5f)
        assertEquals(8, packed.remaining())
        assertEquals(0.25f, packed.float, 1e-6f)
        assertEquals(-0.125f, packed.float, 1e-6f)
    }

    @Test
    fun `32位整型增益后保持小端排布`() {
        val packer = PcmGainPacker()
        // 0.25 满幅 -> 0x2000_0000 -> 减半 0x1000_0000
        val source = bytes(0x00, 0x00, 0x00, 0x20)
        val packed = packer.pack(source, PcmEncoding.INT32, channelCount = 1, gain = 0.5f)
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x00, 0x10), packed.readAll())
    }

    @Test
    fun `末尾不足一帧的零头丢弃且源整体消费`() {
        val packer = PcmGainPacker()
        // 立体声 16 位一帧 4 字节，5 字节里只有 1 帧有效
        val source = bytes(0x00, 0x40, 0x00, 0xC0, 0x7F)
        val packed = packer.pack(source, PcmEncoding.INT16, channelCount = 2, gain = 1f)
        assertEquals(4, packed.remaining())
        assertEquals(0, source.remaining())
    }

    @Test
    fun `空块与不足一帧的块返回空缓冲`() {
        val packer = PcmGainPacker()
        val source = bytes(0x01, 0x02, 0x03)
        val packed = packer.pack(source, PcmEncoding.INT16, channelCount = 2, gain = 1f)
        assertEquals(0, packed.remaining())
        assertEquals(0, source.remaining())
    }

    @Test
    fun `复用缓冲随块大小增长且每次重头填写`() {
        val packer = PcmGainPacker()
        val first = packer.pack(bytes(0x00, 0x40), PcmEncoding.INT16, 1, 1f)
        assertTrue(first.capacity() >= 2)
        first.position(0)
        assertEquals(0.5f, packInt16ToFloat(first.get(0), first.get(1)), 1e-4f)

        val large = ByteArray(64) { 0x01 }
        val second = packer.pack(ByteBuffer.wrap(large), PcmEncoding.INT16, 1, 1f)
        assertEquals(64, second.remaining())
        assertEquals(64, second.capacity())
    }

    private fun packInt16ToFloat(low: Byte, high: Byte): Float {
        val value = ((low.toInt() and 0xFF) or (high.toInt() shl 8)).toShort().toInt()
        return value / 32768f
    }

    @Test
    fun `24位整型可转成浮点写出`() {
        val packer = PcmGainPacker()
        // 0.5 满幅的 24 位小端样本 → 0.5f
        val source = bytes(0x00, 0x00, 0x40, 0x00, 0x00, 0xC0)
        val packed = packer.pack(source, PcmEncoding.INT24, PcmEncoding.FLOAT, channelCount = 2, gain = 1f)
        assertEquals(8, packed.remaining())
        assertEquals(0.5f, packed.float, 1e-6f)
        assertEquals(-0.5f, packed.float, 1e-6f)
    }

    @Test
    fun `同一块重复打包互不污染`() {
        val packer = PcmGainPacker()
        val first = packer.pack(bytes(0x00, 0x40), PcmEncoding.INT16, 1, 0.5f)
        val firstBytes = first.readAll()
        val second = packer.pack(bytes(0x00, 0xC0), PcmEncoding.INT16, 1, 0.5f)
        assertArrayEquals(byteArrayOf(0x00, 0x20), firstBytes)
        assertArrayEquals(byteArrayOf(0x00, 0xE0.toByte()), second.readAll())
    }

    @Test
    fun `淡入先向目标数收束再按目标增益缩放浮点样本`() {
        val packer = PcmGainPacker()
        val source = ByteBuffer.allocateDirect(4100 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(4100) { source.putFloat(0.25f) }
        source.flip()
        val result = packer.pack(source, PcmEncoding.FLOAT, PcmEncoding.FLOAT, 1, 0.5f, 4096)
        result.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0f, result.float, 0f)
        result.position(4095 * 4)
        assertEquals(0.125f, result.float, 1e-4f)
        result.position(4096 * 4)
        assertEquals(0.125f, result.float, 1e-4f)
    }
}
