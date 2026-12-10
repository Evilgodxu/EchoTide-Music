package com.yichao.evilgodxu.data.music.playback.aiff

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.PositionHolder
import com.yichao.evilgodxu.data.music.playback.pcm.FakeExtractorInput
import com.yichao.evilgodxu.data.music.playback.pcm.FakeExtractorOutput
import com.yichao.evilgodxu.data.music.playback.pcm.extractAll
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AIFF 与 AIFC 都只做容器解析，样本按声明字节序原样交出 */
class AiffExtractorTest {

    @Test
    fun `真实 AIFF 样本与源 WAV 载荷仅字节序不同`() {
        val source = File(WAV_FIXTURE).readBytes()
        val extracted = AiffExtractor().extractAll(File(AIFF_FIXTURE).readBytes())

        assertEquals(MimeTypes.AUDIO_RAW, extracted.format.sampleMimeType)
        assertEquals(C.ENCODING_PCM_16BIT_BIG_ENDIAN, extracted.format.pcmEncoding)
        assertEquals(44_100, extracted.format.sampleRate)
        assertEquals(1, extracted.format.channelCount)
        assertArrayEquals(swap16(dataChunkPayload(source)), extracted.samples)
    }

    @Test
    fun `真实 AIFC sowt 样本与源 WAV 载荷逐字节相同`() {
        val source = File(WAV_FIXTURE).readBytes()
        val extracted = AiffExtractor().extractAll(File(SOWT_FIXTURE).readBytes())

        assertEquals(C.ENCODING_PCM_16BIT, extracted.format.pcmEncoding)
        assertEquals(44_100, extracted.format.sampleRate)
        assertArrayEquals(dataChunkPayload(source), extracted.samples)
    }

    @Test
    fun `未压缩大端 24 位按大端编码交出`() {
        val payload = ByteArray(12) { it.toByte() }
        val aiff = form(
            "AIFF",
            "COMM" to commonChunk(2, 2, 24, 48_000),
            "SSND" to soundData(payload),
        )
        val extracted = AiffExtractor().extractAll(aiff)

        assertEquals(C.ENCODING_PCM_24BIT_BIG_ENDIAN, extracted.format.pcmEncoding)
        assertEquals(2, extracted.format.channelCount)
        assertEquals(48_000, extracted.format.sampleRate)
        assertArrayEquals(payload, extracted.samples)
        assertEquals(2L * 1_000_000L / 48_000L, extracted.durationUs)
    }

    @Test
    fun `浮点与整型压缩类型按声明识别`() {
        val float = form(
            "AIFC",
            "COMM" to commonChunk(1, 1, 32, 44_100, "fl32"),
            "SSND" to soundData(ByteArray(8)),
        )
        assertEquals(C.ENCODING_PCM_FLOAT_BIG_ENDIAN, AiffExtractor().extractAll(float).format.pcmEncoding)

        val littleEndian24 = form(
            "AIFC",
            "COMM" to commonChunk(1, 1, 24, 44_100, "sowt"),
            "SSND" to soundData(ByteArray(6)),
        )
        assertEquals(C.ENCODING_PCM_24BIT, AiffExtractor().extractAll(littleEndian24).format.pcmEncoding)
    }

    @Test
    fun `压缩类型不在支持范围时不接管`() {
        val ima4 = form(
            "AIFC",
            "COMM" to commonChunk(1, 16, 16, 44_100, "ima4"),
            "SSND" to soundData(ByteArray(64)),
        )

        assertFalse(AiffExtractor().sniff(FakeExtractorInput(ima4)))
    }

    @Test
    fun `有符号 8 位不接管`() {
        val eightBit = form(
            "AIFF",
            "COMM" to commonChunk(1, 8, 8, 22_050),
            "SSND" to soundData(ByteArray(8)),
        )

        assertFalse(AiffExtractor().sniff(FakeExtractorInput(eightBit)))
    }

    @Test
    fun `SSND 偏移计入样本起点`() {
        val payload = byteArrayOf(1, 2, 3, 4)
        val aiff = form(
            "AIFF",
            "COMM" to commonChunk(1, 2, 16, 8_000),
            "SSND" to soundData(payload, offset = 4),
        )
        val extracted = AiffExtractor().extractAll(aiff)

        assertArrayEquals(payload, extracted.samples)
        // 起点在 SSND 块体之后 4 字节填充处：文件末减去载荷长度
        val dataStart = extracted.seekMap.getSeekPoints(0).first.position
        assertEquals(aiff.size.toLong() - payload.size, dataStart)
    }

    @Test
    fun `跳转按时间落到帧对齐的偏移`() {
        val payload = ByteArray(8_000)
        val aiff = form(
            "AIFF",
            "COMM" to commonChunk(1, 4_000, 16, 8_000),
            "SSND" to soundData(payload),
        )
        val extracted = AiffExtractor().extractAll(aiff)
        val start = extracted.seekMap.getSeekPoints(0).first

        val half = extracted.seekMap.getSeekPoints(250_000).first
        assertEquals(250_000L, half.timeUs)
        assertEquals(start.position + 4_000, half.position)
    }

    @Test
    fun `seek 后从新位置继续出样本`() {
        val payload = ByteArray(8_000)
        val aiff = form(
            "AIFF",
            "COMM" to commonChunk(1, 4_000, 16, 8_000),
            "SSND" to soundData(payload),
        )
        val extractor = AiffExtractor()
        val input = FakeExtractorInput(aiff)
        assertTrue(extractor.sniff(input))
        val output = FakeExtractorOutput()
        extractor.init(output)
        extractor.seek(0, 250_000)

        val positionHolder = PositionHolder()
        assertEquals(Extractor.RESULT_SEEK, extractor.read(input, positionHolder))
        input.seekTo(positionHolder.position)
        assertEquals(Extractor.RESULT_CONTINUE, extractor.read(input, positionHolder))

        assertEquals(250_000L, output.trackOutput.sampleTimes.first())
        assertEquals(4_000, output.trackOutput.samples.size)
    }

    private fun form(type: String, vararg chunks: Pair<String, ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(type.toByteArray(Charsets.ISO_8859_1))
        for ((id, data) in chunks) {
            body.write(id.toByteArray(Charsets.ISO_8859_1))
            body.write(be32(data.size.toLong()))
            body.write(data)
            if (data.size and 1 == 1) body.write(0)
        }
        val bodyBytes = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("FORM".toByteArray(Charsets.ISO_8859_1))
        out.write(be32(bodyBytes.size.toLong()))
        out.write(bodyBytes)
        return out.toByteArray()
    }

    private fun commonChunk(
        channels: Int,
        frames: Int,
        sampleSize: Int,
        sampleRate: Int,
        compression: String? = null,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(be16(channels))
        out.write(be32(frames.toLong()))
        out.write(be16(sampleSize))
        out.write(extendedFloat(sampleRate))
        if (compression != null) {
            out.write(compression.toByteArray(Charsets.ISO_8859_1))
            // 压缩名是 Pascal 字符串，给个空串
            out.write(0)
            out.write(0)
        }
        return out.toByteArray()
    }

    private fun soundData(payload: ByteArray, offset: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(be32(offset.toLong()))
        out.write(be32(0))
        out.write(ByteArray(offset))
        out.write(payload)
        return out.toByteArray()
    }

    /** 80 位扩展浮点：1 位符号 + 15 位指数 + 64 位尾数，尾数隐含整数位 */
    private fun extendedFloat(value: Int): ByteArray {
        val exponent = Math.getExponent(value.toDouble())
        val mantissaBits = value.toLong() shl (EXTENDED_MANTISSA_BITS - exponent)
        val out = ByteArrayOutputStream()
        out.write(be16(EXTENDED_BIAS + exponent))
        for (i in 7 downTo 0) out.write(((mantissaBits ushr (8 * i)) and 0xFF).toByte().toInt())
        return out.toByteArray()
    }

    private fun swap16(payload: ByteArray): ByteArray = ByteArray(payload.size) { i ->
        payload[i xor 1]
    }

    /** 独立走一遍 WAV 的块表（小端），取 data 载荷作参照 */
    private fun dataChunkPayload(bytes: ByteArray): ByteArray {
        var position = 12
        while (position + 8 <= bytes.size) {
            val id = String(bytes, position, 4, Charsets.ISO_8859_1)
            val size = (0 until 4).fold(0L) { value, i ->
                value or ((bytes[position + 4 + i].toLong() and 0xFF) shl (8 * i))
            }
            if (id == "data") {
                return bytes.copyOfRange(position + 8, position + 8 + size.toInt())
            }
            position += 8 + size.toInt() + (size.toInt() and 1)
        }
        error("样本里没有 data 块")
    }

    private fun be16(value: Int): ByteArray =
        byteArrayOf(((value shr 8) and 0xFF).toByte(), (value and 0xFF).toByte())

    private fun be32(value: Long): ByteArray = ByteArray(4) { i ->
        ((value shr (8 * (3 - i))) and 0xFF).toByte()
    }

    private companion object {
        const val WAV_FIXTURE = "src/test/resources/audio/sample.wav"
        const val AIFF_FIXTURE = "src/test/resources/audio/sample.aiff"
        const val SOWT_FIXTURE = "src/test/resources/audio/sample-aifc-sowt.aiff"
        const val EXTENDED_BIAS = 16_383
        const val EXTENDED_MANTISSA_BITS = 63
    }
}
