package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** PCM 直通解码：整帧保留、尾零头丢弃、目标编码写出 */
class PcmPacketDecoderTest {

    private fun decoder(
        sampleFormat: PcmSampleFormat,
        channelCount: Int = 1,
        sampleRate: Int = 44_100,
        bigEndian: Boolean = false,
    ) = PcmPacketDecoder(PcmStreamFormat(sampleFormat, sampleRate, channelCount, bigEndian))

    private fun decodedBytes(
        decoder: PcmPacketDecoder,
        packet: ByteArray,
        encoding: PcmEncoding,
    ): ByteArray {
        decoder.decode(packet, packet.size)
        val out = ByteBuffer.allocateDirect(decoder.frameByteCount(encoding)).order(ByteOrder.LITTLE_ENDIAN)
        val written = decoder.writePcm(out, encoding)
        return ByteArray(written).also { out.position(0); out.get(it) }
    }

    @Test
    fun `16位整型原样写回INT16`() {
        val decoder = decoder(PcmSampleFormat.Signed16, channelCount = 2)
        val packet = byteArrayOf(0x00, 0x40, 0x00, 0xC0.toByte(), 0x34, 0x12, 0x78, 0x56)
        decoder.decode(packet, packet.size)
        assertEquals(2, decoder.sampleCount)
        assertEquals(8, decoder.frameByteCount(PcmEncoding.INT16))
        assertArrayEquals(packet, decodedBytes(decoder, packet, PcmEncoding.INT16))
    }

    @Test
    fun `大端 16 位整型转成小端 INT16`() {
        val decoder = decoder(PcmSampleFormat.Signed16, channelCount = 2, bigEndian = true)
        val packet = byteArrayOf(0x40, 0x00, 0xC0.toByte(), 0x00, 0x12, 0x34, 0x56, 0x78)
        assertArrayEquals(
            byteArrayOf(0x00, 0x40, 0x00, 0xC0.toByte(), 0x34, 0x12, 0x78, 0x56),
            decodedBytes(decoder, packet, PcmEncoding.INT16),
        )
    }

    @Test
    fun `大端 24 位整型转成小端 INT24`() {
        val decoder = decoder(PcmSampleFormat.Signed24, channelCount = 1, bigEndian = true)
        val packet = byteArrayOf(1, 2, 3, 0x80.toByte(), 0x00, 0x01, 4, 5, 6)
        assertArrayEquals(
            byteArrayOf(3, 2, 1, 0x01, 0x00, 0x80.toByte(), 6, 5, 4),
            decodedBytes(decoder, packet, PcmEncoding.INT24),
        )
    }

    @Test
    fun `大端 32 位整型转成小端 INT32`() {
        val decoder = decoder(PcmSampleFormat.Signed32, bigEndian = true)
        val packet = byteArrayOf(0x12, 0x34, 0x56, 0x78, 0x80.toByte(), 0, 0, 1)
        assertArrayEquals(
            byteArrayOf(0x78, 0x56, 0x34, 0x12, 0x01, 0, 0, 0x80.toByte()),
            decodedBytes(decoder, packet, PcmEncoding.INT32),
        )
    }

    @Test
    fun `有符号 8 位转成 16 位整型`() {
        val decoder = decoder(PcmSampleFormat.Signed8)
        val packet = byteArrayOf(0x40, 0xC0.toByte(), 0x00)
        assertArrayEquals(
            byteArrayOf(0x00, 0x40, 0x00, 0xC0.toByte(), 0x00, 0x00),
            decodedBytes(decoder, packet, PcmEncoding.INT16),
        )
    }

    @Test
    fun `大端浮点转成小端浮点写出`() {
        val float32 = decoder(PcmSampleFormat.Float32, channelCount = 2, bigEndian = true)
        val packet = byteArrayOf(0x3F, 0x00, 0x00, 0x00, 0xBF.toByte(), 0x00, 0x00, 0x00)
        float32.decode(packet, packet.size)
        val out = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(8, float32.writePcm(out, PcmEncoding.FLOAT))
        out.position(0)
        assertEquals(0.5f, out.float, 1e-6f)
        assertEquals(-0.5f, out.float, 1e-6f)

        val float64 = decoder(PcmSampleFormat.Float64, bigEndian = true)
        val doublePacket = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
            .putDouble(0.75).array()
        float64.decode(doublePacket, doublePacket.size)
        val converted = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(4, float64.writePcm(converted, PcmEncoding.FLOAT))
        converted.position(0)
        assertTrueClose(0.75f, converted.float)
    }

    @Test
    fun `默认大端序直接缓冲写浮点仍按小端字节序输出`() {
        val decoder = decoder(PcmSampleFormat.Float32, channelCount = 2, bigEndian = true)
        val packet = byteArrayOf(0x3F, 0x00, 0x00, 0x00, 0xBF.toByte(), 0x00, 0x00, 0x00)
        decoder.decode(packet, packet.size)
        // 播放管线复用的直接缓冲保持默认 BIG_ENDIAN，写出的样本仍须是小端
        val out = ByteBuffer.allocateDirect(8)
        assertEquals(8, decoder.writePcm(out, PcmEncoding.FLOAT))
        out.position(0)
        val raw = ByteArray(8)
        out.get(raw)
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0x3F, 0x00, 0x00, 0x00, 0xBF.toByte()),
            raw,
        )
    }

    @Test
    fun `无符号8位转成16位整型`() {
        val decoder = decoder(PcmSampleFormat.Unsigned8)
        val packet = byteArrayOf(0x80.toByte(), 0xFF.toByte(), 0x00)
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0x7F, 0x00, 0x80.toByte()),
            decodedBytes(decoder, packet, PcmEncoding.INT16),
        )
        assertEquals(3, decoder.sampleCount)
    }

    @Test
    fun `24位整型原样写回INT24`() {
        val decoder = decoder(PcmSampleFormat.Signed24, channelCount = 2)
        val packet = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
        assertArrayEquals(packet, decodedBytes(decoder, packet, PcmEncoding.INT24))
        assertEquals(2, decoder.sampleCount)
    }

    @Test
    fun `浮点源转成浮点写出并保留幅度`() {
        val float32 = decoder(PcmSampleFormat.Float32, channelCount = 2)
        val low = java.lang.Float.floatToIntBits(0.25f)
        val high = java.lang.Float.floatToIntBits(-0.5f)
        val packet = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(low).putInt(high).array()
        float32.decode(packet, packet.size)
        val out = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(8, float32.writePcm(out, PcmEncoding.FLOAT))
        out.position(0)
        assertEquals(0.25f, out.float, 1e-6f)
        assertEquals(-0.5f, out.float, 1e-6f)

        val float64 = decoder(PcmSampleFormat.Float64)
        val doublePacket = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putDouble(0.75).array()
        float64.decode(doublePacket, doublePacket.size)
        val converted = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(4, float64.writePcm(converted, PcmEncoding.FLOAT))
        converted.position(0)
        assertTrueClose(0.75f, converted.float)
    }

    @Test
    fun `整型源可写出成浮点`() {
        val decoder = decoder(PcmSampleFormat.Signed16)
        val packet = byteArrayOf(0x00, 0x40)
        decoder.decode(packet, packet.size)
        val out = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(4, decoder.writePcm(out, PcmEncoding.FLOAT))
        out.position(0)
        assertTrueClose(0.5f, out.float)
    }

    @Test
    fun `末尾不足一帧的零头丢弃`() {
        val decoder = decoder(PcmSampleFormat.Signed16, channelCount = 2)
        val packet = byteArrayOf(0x00, 0x40, 0x00, 0xC0.toByte(), 0x7F)
        decoder.decode(packet, packet.size)
        assertEquals(1, decoder.sampleCount)
        assertEquals(4, decoder.frameByteCount(PcmEncoding.INT16))
        assertArrayEquals(
            byteArrayOf(0x00, 0x40, 0x00, 0xC0.toByte()),
            decodedBytes(decoder, packet, PcmEncoding.INT16),
        )
    }

    @Test
    fun `空包与不足一帧的包解不出样本`() {
        val decoder = decoder(PcmSampleFormat.Signed24, channelCount = 2)
        decoder.decode(ByteArray(0), 0)
        assertEquals(0, decoder.sampleCount)
        assertEquals(0, decoder.frameByteCount(PcmEncoding.INT24))
        val out = ByteBuffer.allocateDirect(16)
        assertEquals(0, decoder.writePcm(out, PcmEncoding.INT24))

        val short = byteArrayOf(1, 2, 3, 4, 5)
        decoder.decode(short, short.size)
        assertEquals(0, decoder.sampleCount)
        assertEquals(0, decoder.writePcm(out, PcmEncoding.INT24))
    }

    @Test
    fun `新包覆盖上一包且样本数随之更新`() {
        val decoder = decoder(PcmSampleFormat.Signed16)
        val first = byteArrayOf(1, 2, 3, 4)
        assertArrayEquals(first, decodedBytes(decoder, first, PcmEncoding.INT16))
        assertEquals(2, decoder.sampleCount)
        val second = byteArrayOf(9, 8)
        assertArrayEquals(second, decodedBytes(decoder, second, PcmEncoding.INT16))
        assertEquals(1, decoder.sampleCount)
    }

    private fun assertTrueClose(expected: Float, actual: Float) {
        assertTrue("期望 $expected，实际 $actual", abs(expected - actual) <= 1e-6f)
    }
}