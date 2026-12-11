package com.yichao.evilgodxu.data.music.playback.pcm

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import com.yichao.evilgodxu.data.music.playback.wav.WavExtractor
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 加载器的一次 read 常常只给半块，样本边界不能因此落到帧中间 */
class PcmAudioStreamShortReadTest {

    @Test
    fun `短读时仍按整帧切分样本`() {
        val payload = ByteArray(SAMPLE_BYTES) { (it * 31 % 251).toByte() }
        val extracted = WavExtractor().extractWithShortReads(
            wav(payload),
            maxReadBytes = SHORT_READ_BYTES,
        )

        assertArrayEquals(payload, extracted.samples)
        assertTrue(
            "样本长度须整帧：${extracted.sampleSizes.distinct()}",
            extracted.sampleSizes.all { it % FRAME_BYTES == 0 },
        )
        assertEquals(payload.size, extracted.sampleSizes.sum())
        assertEquals(payload.size / FRAME_BYTES * 1_000_000L / SAMPLE_RATE, extracted.durationUs)
    }

    /** 触发短读的加载器：每次 sampleData 只给出 maxReadBytes 字节 */
    private fun WavExtractor.extractWithShortReads(
        bytes: ByteArray,
        maxReadBytes: Int,
    ): ShortReadResult {
        val input = FakeExtractorInput(bytes)
        check(sniff(input)) { "嗅探未通过" }
        val output = ShortReadOutput(maxReadBytes)
        init(output)
        val positionHolder = PositionHolder()
        var calls = 0
        while (true) {
            check(calls++ < MAX_READ_CALLS) { "读取次数超限，可能原地空转" }
            when (read(input, positionHolder)) {
                Extractor.RESULT_END_OF_INPUT -> break
                Extractor.RESULT_SEEK -> input.seekTo(positionHolder.position)
            }
        }
        return ShortReadResult(
            samples = output.samples,
            sampleSizes = output.sampleSizes,
            durationUs = output.durationUs,
        )
    }

    private class ShortReadResult(
        val samples: ByteArray,
        val sampleSizes: List<Int>,
        val durationUs: Long,
    )

    private class ShortReadOutput(private val maxReadBytes: Int) : ExtractorOutput,
        TrackOutput {

        private val sampleBytes = ByteArrayOutputStream()

        val sampleSizes = mutableListOf<Int>()

        var durationUs: Long = C.TIME_UNSET
            private set

        val samples: ByteArray
            get() = sampleBytes.toByteArray()

        override fun track(id: Int, type: Int): TrackOutput = this

        override fun endTracks() = Unit

        override fun seekMap(seekMap: SeekMap) = Unit

        override fun format(format: Format) = Unit

        override fun durationUs(durationUs: Long) {
            this.durationUs = durationUs
        }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int,
        ): Int {
            val buffer = ByteArray(minOf(length, maxReadBytes))
            val read = input.read(buffer, 0, buffer.size)
            if (read == C.RESULT_END_OF_INPUT) return C.RESULT_END_OF_INPUT
            sampleBytes.write(buffer, 0, read)
            return read
        }

        override fun sampleData(buffer: ParsableByteArray, length: Int, sampleDataPart: Int) {
            error("测试不走内存缓冲入口")
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) {
            sampleSizes += size
        }
    }

    private fun wav(payload: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        body.write("fmt ".toByteArray(Charsets.ISO_8859_1))
        body.write(le32(16))
        body.write(le16(1))
        body.write(le16(CHANNELS))
        body.write(le32(SAMPLE_RATE.toLong()))
        body.write(le32((SAMPLE_RATE * CHANNELS * 2).toLong()))
        body.write(le16(CHANNELS * 2))
        body.write(le16(16))
        body.write("data".toByteArray(Charsets.ISO_8859_1))
        body.write(le32(payload.size.toLong()))
        body.write(payload)
        val chunks = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.ISO_8859_1))
        out.write(le32(chunks.size + 4L))
        out.write("WAVE".toByteArray(Charsets.ISO_8859_1))
        out.write(chunks)
        return out.toByteArray()
    }

    private fun le16(value: Int): ByteArray =
        byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())

    private fun le32(value: Long): ByteArray = ByteArray(4) { index ->
        ((value shr (8 * index)) and 0xFF).toByte()
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 2
        const val FRAME_BYTES = CHANNELS * 2
        const val SAMPLE_BYTES = 65532 * 3 + 1_000
        const val SHORT_READ_BYTES = 1_001
        const val MAX_READ_CALLS = 100_000
    }
}
