package com.yichao.evilgodxu.data.music.playback.aiff

import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.AiffCompression
import com.yichao.evilgodxu.data.music.playback.container.AiffCompressedStreamFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** 码流取自 ffmpeg 生成的 AIFF-C，PCM 参考值取自 ffmpeg 对同一文件的解码结果 */
class AiffCompressedDecoderTest {

    @Test
    fun `ulaw 解出 16 位 PCM`() {
        val decoder = decoder(AiffCompression.Ulaw, channels = 1)
        val encoded = base64("/8i6s6+vsrnG70o7My8vMg==")
        decoder.decode(encoded, encoded.size)
        assertEquals(16, decoder.sampleCount)
        assertArrayEquals(
            intArrayOf(0, 1372, 2620, 3516, 4092, 4092, 3644, 2748, 1500, 132, -1244, -2492, -3516, -4092, -4092, -3644),
            pcm16(decoder),
        )
    }

    @Test
    fun `alaw 解出 16 位 PCM`() {
        val decoder = decoder(AiffCompression.Alaw, channels = 1)
        val encoded = base64("1eCRnpqamZDi3WYWHhoaGQ==")
        decoder.decode(encoded, encoded.size)
        assertEquals(16, decoder.sampleCount)
        assertArrayEquals(
            intArrayOf(8, 1376, 2624, 3520, 4032, 4032, 3648, 2752, 1504, 136, -1248, -2496, -3520, -4032, -4032, -3648),
            pcm16(decoder),
        )
    }

    @Test
    fun `ima4 单声道逐包解码并延续声道状态`() {
        val decoder = decoder(AiffCompression.Ima4, channels = 1)
        val packets = base64("AABwd3d3yrqqEFM0IwLJ66ubCFM0MxG5zcuqCEJEMhGozAO3rJsJMjZDEajLrasJMkUzEqDMvKuJQUQzIqDbzKoKMEQ=")
        decoder.decode(packets, 34)
        assertEquals(64, decoder.sampleCount)
        val first = pcm16(decoder)
        decoder.decode(packets.copyOfRange(34, 68), 34)
        assertEquals(64, decoder.sampleCount)
        val second = pcm16(decoder)
        assertArrayEquals(IMA4_MONO_128.copyOfRange(0, 64), first)
        assertArrayEquals(IMA4_MONO_128.copyOfRange(64, 128), second)
    }

    @Test
    fun `ima4 立体声按声道块解码为交错样本`() {
        val decoder = decoder(AiffCompression.Ima4, channels = 2)
        val packet = base64(
            "AABwd3dHvMuaGEM1IwG5zburGGNDMxG53MuaCEJTIwKozAAAcHd3R7zLmhhDNSMBuc27qxhjQzMRudzLmghCUyMCqMw=",
        )
        decoder.decode(packet, packet.size)
        assertEquals(64, decoder.sampleCount)
        assertArrayEquals(IMA4_STEREO_128, pcm16(decoder))
    }

    @Test
    fun `解码输出字节数与写出编码一致并可按 24 位写出`() {
        val format = AiffCompressedStreamFormat(AiffCompression.Ulaw, 8_000, 2)
        val decoder = AiffCompressedDecoder(format)
        val encoded = ByteArray(8) { (it * 17).toByte() }
        decoder.decode(encoded, encoded.size)
        assertEquals(4, decoder.sampleCount)
        assertEquals(16, decoder.frameByteCount(PcmEncoding.INT16))
        assertEquals(24, decoder.frameByteCount(PcmEncoding.INT24))

        val out16 = ByteBuffer.allocateDirect(16)
        val written = decoder.writePcm(out16, PcmEncoding.INT16)
        assertEquals(16, written)
        out16.flip()
        val samples16 = ShortArray(8)
        out16.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples16)

        val out24 = ByteBuffer.allocateDirect(24)
        assertEquals(24, decoder.writePcm(out24, PcmEncoding.INT24))
        out24.flip()
        out24.order(ByteOrder.LITTLE_ENDIAN)
        for (i in samples16.indices) {
            val b0 = out24.get(i * 3).toInt() and 0xFF
            val b1 = out24.get(i * 3 + 1).toInt() and 0xFF
            val b2 = out24.get(i * 3 + 2).toInt()
            val value24 = (b0 shl 8) or (b1 shl 16) or (b2 shl 24)
            assertEquals(samples16[i].toInt() shl 8, value24 shr 8)
        }
    }

    @Test
    fun `包长度不足抛出非法参数`() {
        val decoder = decoder(AiffCompression.Ima4, channels = 2)
        assertThrows(IllegalArgumentException::class.java) {
            decoder.decode(ByteArray(67), 67)
        }
    }

    private fun decoder(compression: AiffCompression, channels: Int): AiffCompressedDecoder =
        AiffCompressedDecoder(AiffCompressedStreamFormat(compression, 8_000, channels))

    private fun pcm16(decoder: AiffCompressedDecoder): IntArray {
        val bytes = ByteArray(decoder.frameByteCount(PcmEncoding.INT16))
        val out = ByteBuffer.allocateDirect(bytes.size)
        val written = decoder.writePcm(out, PcmEncoding.INT16)
        assertEquals(bytes.size, written)
        out.flip()
        val shorts = ShortArray(bytes.size / 2)
        out.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
        return IntArray(shorts.size) { shorts[it].toInt() }
    }

    private fun base64(text: String): ByteArray = Base64.getDecoder().decode(text)

    private companion object {
        val IMA4_MONO_128 = intArrayOf(
            0, 11, 41, 104, 240, 533, 1164, 2521, 1551, -36, -1102, -2460, -3341, -4142, -3997, -3600,
            -2759, -1555, -113, 1245, 2478, 3279, 4007, 4139, 3779, 2794, 1867, 303, -1189, -2159, -3392, -3872,
            -4017, -3885, -3044, -1840, -398, 960, 2193, 3314, 3750, 4147, 3787, 3021, 1927, 616, -617, -2059,
            -3029, -3910, -4070, -3925, -3263, -2180, -869, 718, 1784, 3142, 3670, 4150, 4005, 3343, 2260, 949,
            -638, -1704, -3062, -3590, -4070, -3925, -3263, -2422, -999, 359, 1592, 3034, 3616, 4144, 3984, 3256,
            2329, 1246, -356, -1422, -2780, -3661, -4141, -3996, -3334, -2493, -1289, 153, 1511, 2744, 3545, 3981,
            4113, 3512, 2527, 1335, -107, -1465, -2698, -3499, -3935, -4067, -3707, -2722, -1530, -88, 1270, 2503,
            3304, 4032, 4164, 3563, 2797, 1703, 392, -1195, -2261, -3231, -4112, -3952, -3807, -2880, -1797, -486,
        )

        val IMA4_STEREO_128 = intArrayOf(
            0, 0, 11, 11, 41, 41, 104, 104, 240, 240, 533, 533, 1164, 1164, 1978, 1978,
            993, 993, 66, 66, -775, -775, -1760, -1760, -2422, -2422, -2782, -2782, -2891, -2891, -2593, -2593,
            -1960, -1960, -1220, -1220, -126, -126, 893, 893, 1820, 1820, 2421, 2421, 2749, 2749, 2848, 2848,
            2577, 2577, 2002, 2002, 1181, 1181, 196, 196, -731, -731, -1572, -1572, -2338, -2338, -2835, -2835,
            -2925, -2925, -2679, -2679, -2157, -2157, -1273, -1273, -432, -432, 553, 553, 1480, 1480, 2321, 2321,
            2649, 2649, 2947, 2947, 2676, 2676, 2101, 2101, 1429, 1429, 434, 434, -493, -493, -1576, -1576,
            -2304, -2304, -2701, -2701, -2821, -2821, -2712, -2712, -2215, -2215, -1401, -1401, -635, -635,
            459, 459, 1478, 1478, 2140, 2140, 2741, 2741, 2850, 2850, 2751, 2751, 2299, 2299, 1559, 1559,
            664, 664,
        )
    }
}