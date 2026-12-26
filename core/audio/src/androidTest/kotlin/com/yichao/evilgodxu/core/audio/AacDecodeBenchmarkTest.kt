package com.yichao.evilgodxu.core.audio

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.aac.AacNativeDecoder
import com.yichao.evilgodxu.core.audio.codec.PcmEncoding
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AAC 解码核的真机耗时标尺，不做断言，只出报告。
 *
 * 两个口径对应两处调用：只解帧、解帧后写浮点 PCM（分析链路走的是这一档）。
 * 重复多组取最好一组，抵消调度与降频抖动。报告写到 external files 下的 aac-bench.txt。
 */
@RunWith(AndroidJUnit4::class)
class AacDecodeBenchmarkTest {

    @Test
    fun `解码核的耗时与实时倍率`() {
        val report = StringBuilder()
        val extracted = extract()
        report.line(
            String.format(
                Locale.ROOT,
                "%s  %d ch  %d 帧  %.2f 秒音频",
                FIXTURE,
                extracted.channels,
                extracted.frames.size,
                extracted.totalSamples.toDouble() / extracted.sampleRate,
            ),
        )
        report.line("warmup $WARMUP_ROUNDS 轮，每组 $MEASURE_ROUNDS 轮，重复 $REPEATS 组")
        report.line("")
        report.row("只解帧", measure(extracted, writePcm = false), extracted)
        report.row("解帧+FLOAT", measure(extracted, writePcm = true), extracted)

        val text = report.toString()
        outputFile().writeText(text)
        text.lineSequence().forEach { println("AAC-BENCH $it") }
    }

    private fun measure(extracted: Extracted, writePcm: Boolean): Timing {
        AacNativeDecoder(
            csd = extracted.csd,
            sampleRate = extracted.sampleRate,
            declaredChannels = extracted.channels,
            // 与频谱分析同一条路：核内降成单声道
            outputChannels = 1,
        ).use { decoder ->
            val pcm = ByteBuffer.allocateDirect(MAX_PCM_BYTES)
            repeat(WARMUP_ROUNDS) { decodeRound(decoder, extracted.frames, pcm, writePcm) }
            return (1..REPEATS).map {
                val start = System.nanoTime()
                repeat(MEASURE_ROUNDS) { decodeRound(decoder, extracted.frames, pcm, writePcm) }
                val elapsed = System.nanoTime() - start
                Timing(frameUs = elapsed / 1000.0 / (MEASURE_ROUNDS.toLong() * extracted.frames.size))
            }.minBy { it.frameUs }
        }
    }

    private fun decodeRound(
        decoder: AacNativeDecoder,
        frames: List<ByteArray>,
        pcm: ByteBuffer,
        writePcm: Boolean,
    ) {
        frames.forEach { frame ->
            decoder.decode(frame, frame.size)
            if (writePcm) {
                pcm.clear()
                decoder.writePcm(pcm, PcmEncoding.FLOAT)
            }
        }
    }

    /** 用 MediaExtractor 拆包一次，测量时只跑解码 */
    private fun extract(): Extracted {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.getExternalFilesDir(null), FIXTURE)
        require(file.isFile) { "缺少夹具 ${file.absolutePath}" }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ==
                    MediaFormat.MIMETYPE_AUDIO_AAC
            } ?: error("$FIXTURE 没有 AAC 轨道")
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val csd = requireNotNull(format.getByteBuffer("csd-0")) {
                "$FIXTURE 缺少 AudioSpecificConfig"
            }.let { buffer -> ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) } }

            val frames = mutableListOf<ByteArray>()
            val input = ByteBuffer.allocateDirect(MAX_FRAME_BYTES)
            while (true) {
                input.clear()
                val size = extractor.readSampleData(input, 0)
                if (size < 0) break
                input.position(0)
                input.limit(size)
                val bytes = ByteArray(size)
                input.get(bytes)
                frames += bytes
                if (!extractor.advance()) break
            }

            // 输出参数以核为准：SBR 会把采样率翻倍，容器声明的是核心采样率
            var totalSamples = 0L
            var outputRate = sampleRate
            AacNativeDecoder(csd, sampleRate, channels, outputChannels = 1).use { decoder ->
                frames.forEach { frame ->
                    decoder.decode(frame, frame.size)
                    totalSamples += decoder.sampleCount
                }
                outputRate = decoder.actualSampleRate().takeIf { it > 0 } ?: sampleRate
            }
            return Extracted(channels, outputRate, csd, frames, totalSamples)
        } finally {
            extractor.release()
        }
    }

    private fun outputFile(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return File(context.getExternalFilesDir(null) ?: context.filesDir, REPORT_NAME)
    }

    private fun StringBuilder.line(text: String) {
        append(text).append('\n')
    }

    private fun StringBuilder.row(label: String, timing: Timing, extracted: Extracted) {
        val seconds = extracted.totalSamples.toDouble() / extracted.sampleRate
        val wall = timing.frameUs * extracted.frames.size * 1e-6
        append(
            String.format(
                Locale.ROOT,
                "  %-11s %7.2f µs/帧  %7.1f× 实时",
                label,
                timing.frameUs,
                seconds / wall,
            ),
        ).append('\n')
    }

    private data class Timing(val frameUs: Double)

    private data class Extracted(
        val channels: Int,
        val sampleRate: Int,
        val csd: ByteArray,
        val frames: List<ByteArray>,
        val totalSamples: Long,
    )

    private companion object {
        const val FIXTURE = "bench/tone-120s.m4a"
        const val MAX_FRAME_BYTES = 8 * 1024
        const val MAX_PCM_BYTES = 2048 * 2 * 4
        const val WARMUP_ROUNDS = 3
        const val MEASURE_ROUNDS = 3
        const val REPEATS = 3
        const val REPORT_NAME = "aac-bench.txt"
    }
}