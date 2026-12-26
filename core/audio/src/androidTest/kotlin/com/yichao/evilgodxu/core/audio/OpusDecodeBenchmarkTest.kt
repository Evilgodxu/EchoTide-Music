package com.yichao.evilgodxu.core.audio

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.codec.PcmEncoding
import com.yichao.evilgodxu.core.audio.opus.OpusNativeDecoder
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opus 解码核的真机耗时标尺，不做断言，只出报告。
 *
 * 两个口径对应两处调用：只解包、解包后写浮点 PCM。每个夹具重复多组取最好一组，
 * 抵消调度与降频抖动。报告写到 external files 下的 opus-bench.txt。
 */
@RunWith(AndroidJUnit4::class)
class OpusDecodeBenchmarkTest {

    @Test
    fun `解码核的耗时与实时倍率`() {
        val report = StringBuilder()
        report.line("夹具 ${FIXTURES.size} 个，warmup $WARMUP_ROUNDS 轮，每组 $MEASURE_ROUNDS 轮，重复 $REPEATS 组")
        FIXTURES.forEach { name ->
            val extracted = extract(name)
            report.line("")
            report.line(
                String.format(
                    Locale.ROOT,
                    "%s  %d ch  %d 包  %.2f 秒音频",
                    name,
                    extracted.channels,
                    extracted.packets.size,
                    extracted.totalSamples.toDouble() / OUTPUT_SAMPLE_RATE,
                ),
            )
            report.row("只解包", measure(extracted, null), extracted)
            report.row("解包+FLOAT", measure(extracted, PcmEncoding.FLOAT), extracted)
            report.row("解包+INT16", measure(extracted, PcmEncoding.INT16), extracted)
        }

        val text = report.toString()
        outputFile().writeText(text)
        text.lineSequence().forEach { println("OPUS-BENCH $it") }
    }

    private fun measure(extracted: Extracted, encoding: PcmEncoding?): Timing {
        val decoder = OpusNativeDecoder(extracted.channels, csd = extracted.csd)
        val pcm = ByteBuffer.allocateDirect(MAX_PCM_BYTES)
        try {
            repeat(WARMUP_ROUNDS) { decodeRound(decoder, extracted.packets, pcm, encoding) }
            return (1..REPEATS).map {
                val start = System.nanoTime()
                repeat(MEASURE_ROUNDS) { decodeRound(decoder, extracted.packets, pcm, encoding) }
                val elapsed = System.nanoTime() - start
                val packets = MEASURE_ROUNDS.toLong() * extracted.packets.size
                Timing(packetUs = elapsed / 1000.0 / packets)
            }.minBy { it.packetUs }
        } finally {
            decoder.close()
        }
    }

    private fun decodeRound(
        decoder: OpusNativeDecoder,
        packets: List<ByteArray>,
        pcm: ByteBuffer,
        encoding: PcmEncoding?,
    ) {
        packets.forEach { packet ->
            decoder.decode(packet, packet.size)
            if (encoding != null) {
                pcm.clear()
                decoder.writePcm(pcm, encoding)
            }
        }
    }

    /** 用 MediaExtractor 拆包一次，测量时只跑解码 */
    private fun extract(name: String): Extracted {
        val file = writeCacheFile(name)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ==
                    MediaFormat.MIMETYPE_AUDIO_OPUS
            } ?: error("$name 没有 Opus 轨道")
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val csd = requireNotNull(format.getByteBuffer("csd-0")) {
                "$name 缺少 OpusHead"
            }.let { buffer -> ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) } }

            val packets = mutableListOf<ByteArray>()
            val input = ByteBuffer.allocateDirect(MAX_PACKET_BYTES)
            while (true) {
                input.clear()
                val size = extractor.readSampleData(input, 0)
                if (size < 0) break
                input.position(0)
                input.limit(size)
                val bytes = ByteArray(size)
                input.get(bytes)
                packets += bytes
                if (!extractor.advance()) break
            }

            var totalSamples = 0L
            OpusNativeDecoder(channels, csd = csd).use { decoder ->
                packets.forEach { packet ->
                    decoder.decode(packet, packet.size)
                    totalSamples += decoder.sampleCount
                }
            }
            return Extracted(channels, csd, packets, totalSamples)
        } finally {
            extractor.release()
            file.delete()
        }
    }

    private fun writeCacheFile(name: String): File {
        // 音频夹具在测试 APK 的 assets 里，要用 instrumentation context 读
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(instrumentation.targetContext.cacheDir, name)
        instrumentation.context.assets.open("audio/$name").use { source ->
            file.outputStream().use { sink -> source.copyTo(sink) }
        }
        return file
    }

    private fun outputFile(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return File(context.getExternalFilesDir(null) ?: context.filesDir, REPORT_NAME)
    }

    private fun StringBuilder.line(text: String) {
        append(text).append('\n')
    }

    private fun StringBuilder.row(label: String, timing: Timing, extracted: Extracted) {
        val realtime = extracted.totalSamples.toDouble() /
            (timing.packetUs * extracted.packets.size * 1e-6) / OUTPUT_SAMPLE_RATE
        append(
            String.format(
                Locale.ROOT,
                "  %-11s %7.2f µs/包  %7.1f× 实时",
                label,
                timing.packetUs,
                realtime,
            ),
        ).append('\n')
    }

    private data class Timing(val packetUs: Double)

    private data class Extracted(
        val channels: Int,
        val csd: ByteArray,
        val packets: List<ByteArray>,
        val totalSamples: Long,
    )

    private companion object {
        /** 纯 CELT 立体声与纯 SILK 单声道各一，覆盖两条合成路径 */
        val FIXTURES = listOf("opus-celt-stereo-128k.opus", "opus-silk-mono-12k.opus")

        const val OUTPUT_SAMPLE_RATE = 48_000
        const val MAX_PACKET_BYTES = 1275
        const val MAX_PCM_BYTES = 5760 * 2 * 4
        const val WARMUP_ROUNDS = 3
        const val MEASURE_ROUNDS = 8
        const val REPEATS = 3
        const val REPORT_NAME = "opus-bench.txt"
    }
}