package com.yichao.evilgodxu.data.music.playback.wav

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

/** WAV 解析只做容器与直通，样本字节与源文件必须完全一致 */
class WavExtractorTest {

    @Test
    fun `PCM16 单声道逐字节直通并给出时长`() {
        val payload = byteArrayOf(0x00, 0x00, 0x01, 0x00, 0xFF.toByte(), 0x7F, 0x00, 0x80.toByte())
        val extracted = WavExtractor().extractAll(riff("fmt " to fmtChunk(1, 1, 44_100, 16), "data" to payload))

        assertEquals(MimeTypes.AUDIO_RAW, extracted.format.sampleMimeType)
        assertEquals(C.ENCODING_PCM_16BIT, extracted.format.pcmEncoding)
        assertEquals(44_100, extracted.format.sampleRate)
        assertEquals(1, extracted.format.channelCount)
        assertArrayEquals(payload, extracted.samples)
        assertEquals(listOf(0L), extracted.sampleTimes)
        // 4 帧 @44.1kHz
        assertEquals(4L * 1_000_000L / 44_100L, extracted.durationUs)
        assertEquals(extracted.durationUs, extracted.seekMap.getDurationUs())
    }

    @Test
    fun `未知块与奇数块按偶数字节对齐跳过`() {
        val payload = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        val wav = riff(
            "JUNK" to ByteArray(5),
            "fmt " to fmtChunk(1, 2, 48_000, 16),
            "LIST" to "INFOISFT\u0000".toByteArray(Charsets.ISO_8859_1),
            "data" to payload,
        )
        val extracted = WavExtractor().extractAll(wav)

        assertEquals(2, extracted.format.channelCount)
        assertEquals(48_000, extracted.format.sampleRate)
        assertArrayEquals(payload, extracted.samples)
    }

    @Test
    fun `EXTENSIBLE 容器按子格式识别浮点`() {
        val payload = ByteArray(16) { 0x40 }
        val wav = riff(
            "fmt " to fmtChunk(WAVE_FORMAT_EXTENSIBLE, 2, 96_000, 32, FLOAT_SUB_FORMAT),
            "data" to payload,
        )
        val extracted = WavExtractor().extractAll(wav)

        assertEquals(C.ENCODING_PCM_FLOAT, extracted.format.pcmEncoding)
        assertEquals(2, extracted.format.channelCount)
        assertEquals(96_000, extracted.format.sampleRate)
        assertArrayEquals(payload, extracted.samples)
    }

    @Test
    fun `压缩变体不接管`() {
        // 6 = A-law，8 位只有名义位深，不是线性 PCM
        val alaw = riff("fmt " to fmtChunk(6, 1, 8_000, 8), "data" to ByteArray(16))

        assertFalse(WavExtractor().sniff(FakeExtractorInput(alaw)))
    }

    @Test
    fun `data 块长度虚高时按实际剩余计`() {
        val payload = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val wav = riffWithDeclaredDataSize(fmtChunk(1, 1, 44_100, 16), payload, 0xFFFF_FFFFL)
        val extracted = WavExtractor().extractAll(wav)

        assertArrayEquals(payload, extracted.samples)
        assertEquals(4L * 1_000_000L / 44_100L, extracted.durationUs)
    }

    @Test
    fun `跳转按时间落到帧对齐的偏移`() {
        val payload = ByteArray(16_000)
        val wav = riff("fmt " to fmtChunk(1, 1, 8_000, 16), "data" to payload)
        val extracted = WavExtractor().extractAll(wav)
        val start = extracted.seekMap.getSeekPoints(0).first

        val half = extracted.seekMap.getSeekPoints(500_000).first
        assertEquals(500_000L, half.timeUs)
        assertEquals(start.position + 8_000, half.position)
    }

    @Test
    fun `seek 后从新位置继续出样本`() {
        val payload = ByteArray(16_000)
        val wav = riff("fmt " to fmtChunk(1, 1, 8_000, 16), "data" to payload)
        val extractor = WavExtractor()
        val input = FakeExtractorInput(wav)
        assertTrue(extractor.sniff(input))
        val output = FakeExtractorOutput()
        extractor.init(output)
        extractor.seek(0, 500_000)

        val positionHolder = PositionHolder()
        assertEquals(Extractor.RESULT_SEEK, extractor.read(input, positionHolder))
        input.seekTo(positionHolder.position)
        assertEquals(Extractor.RESULT_CONTINUE, extractor.read(input, positionHolder))

        assertEquals(500_000L, output.trackOutput.sampleTimes.first())
        assertEquals(8_000, output.trackOutput.samples.size)
    }

    @Test
    fun `真实样本与源文件 data 载荷一致`() {
        val source = File(FIXTURE).readBytes()
        val extracted = WavExtractor().extractAll(source)

        assertEquals(C.ENCODING_PCM_16BIT, extracted.format.pcmEncoding)
        assertEquals(44_100, extracted.format.sampleRate)
        assertEquals(1, extracted.format.channelCount)
        assertArrayEquals(dataChunkPayload(source), extracted.samples)
    }

    private fun riff(vararg chunks: Pair<String, ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(WAVE_MAGIC)
        for ((id, data) in chunks) {
            body.write(id.toByteArray(Charsets.ISO_8859_1))
            body.write(le32(data.size.toLong()))
            body.write(data)
            // 块按偶数字节对齐
            if (data.size and 1 == 1) body.write(0)
        }
        return riffWithBody(body.toByteArray())
    }

    private fun riffWithDeclaredDataSize(fmt: ByteArray, payload: ByteArray, declaredSize: Long): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(WAVE_MAGIC)
        body.write("fmt ".toByteArray(Charsets.ISO_8859_1))
        body.write(le32(fmt.size.toLong()))
        body.write(fmt)
        body.write("data".toByteArray(Charsets.ISO_8859_1))
        body.write(le32(declaredSize))
        body.write(payload)
        return riffWithBody(body.toByteArray())
    }

    private fun riffWithBody(body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.ISO_8859_1))
        out.write(le32(body.size.toLong()))
        out.write(body)
        return out.toByteArray()
    }

    private fun fmtChunk(
        tag: Int,
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        subFormat: Int? = null,
    ): ByteArray {
        val blockAlign = channels * bitsPerSample / 8
        val out = ByteArrayOutputStream()
        out.write(le16(tag))
        out.write(le16(channels))
        out.write(le32(sampleRate.toLong()))
        out.write(le32(sampleRate.toLong() * blockAlign))
        out.write(le16(blockAlign))
        out.write(le16(bitsPerSample))
        if (subFormat != null) {
            out.write(le16(22))
            out.write(le16(bitsPerSample))
            out.write(le32(0))
            // 子格式 GUID：首两字节即真实格式标记，其余为固定余段
            out.write(le16(subFormat))
            out.write(ByteArray(14))
        }
        return out.toByteArray()
    }

    /** 独立走一遍块表，取 data 载荷作参照 */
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

    private fun le16(value: Int): ByteArray =
        byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())

    private fun le32(value: Long): ByteArray = ByteArray(4) { i ->
        ((value shr (8 * i)) and 0xFF).toByte()
    }

    private companion object {
        const val FIXTURE = "src/test/resources/audio/sample.wav"
        const val WAVE_FORMAT_EXTENSIBLE = 0xFFFE
        const val FLOAT_SUB_FORMAT = 0x0003
        val WAVE_MAGIC = "WAVE".toByteArray(Charsets.ISO_8859_1)
    }
}
