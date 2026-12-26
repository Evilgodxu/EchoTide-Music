package com.yichao.evilgodxu.core.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.codec.PcmEncoding
import com.yichao.evilgodxu.core.audio.flac.FlacNativeDecoder
import com.yichao.evilgodxu.core.audio.flac.FlacSpecificConfig
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith

/**
 * FLAC 解码核的真机耗时标尺，不做断言，只出报告。
 *
 * 两条口径对应两处调用：只解帧、解帧后写整型 PCM。每个夹具重复多组取最好一组与中位数，
 * 抵消调度与降频抖动。报告写到 external files 下的 flac-bench.txt。
 */
@RunWith(AndroidJUnit4::class)
class FlacDecodeBenchmarkTest {

    @Test
    fun `解码核的耗时与实时倍率`() {
        val report = StringBuilder()
        report.line("夹具 ${CASES.size} 个，warmup $WARMUP_ROUNDS 轮，每组 $MEASURE_ROUNDS 轮，重复 $REPEATS 组")
        CASES.forEach { name ->
            val file = readAsset(name)
            val config = requireNotNull(FlacSpecificConfig.parse(file)) { "$name 的 STREAMINFO 无法解析" }
            val frames = frameRanges(file, config)
            val encoding = if (config.bitsPerSample > 16) PcmEncoding.INT32 else PcmEncoding.INT16
            val totalSamples = frames.sumOf { it.third.toLong() }

            report.line("")
            report.line(
                String.format(
                    Locale.ROOT,
                    "%s  %d bit / %d Hz / %d ch  %d 帧  %.1f 秒音频",
                    name,
                    config.bitsPerSample,
                    config.sampleRate,
                    config.channelCount,
                    frames.size,
                    totalSamples.toDouble() / config.sampleRate,
                ),
            )
            report.row("只解帧", measure(file, config, frames, null, totalSamples))
            report.row("解帧+PCM", measure(file, config, frames, encoding, totalSamples))
        }

        val text = report.toString()
        outputFile().writeText(text)
        text.lineSequence().forEach { println("FLAC-BENCH $it") }
    }

    /** 逐帧解一遍；返回 (偏移, 字节数, 样本数) */
    private fun frameRanges(
        file: ByteArray,
        config: FlacSpecificConfig,
    ): List<Triple<Int, Int, Int>> {
        val ranges = mutableListOf<Triple<Int, Int, Int>>()
        FlacNativeDecoder(config).use { decoder ->
            var offset = audioOffset(file)
            while (offset < file.size) {
                decoder.decode(file, offset, file.size - offset)
                ranges += Triple(offset, decoder.consumedBytes, decoder.sampleCount)
                offset += decoder.consumedBytes
            }
        }
        return ranges
    }

    /** 重复若干组，每组解若干轮，取耗时最低的一组（同组内两个指标自洽） */
    private fun measure(
        file: ByteArray,
        config: FlacSpecificConfig,
        frames: List<Triple<Int, Int, Int>>,
        encoding: PcmEncoding?,
        totalSamples: Long,
    ): Timing {
        val out = ByteBuffer.allocateDirect(
            config.maxBlockSize * config.channelCount * (encoding?.bytesPerSample ?: 4),
        )
        val decoder = FlacNativeDecoder(config)
        try {
            repeat(WARMUP_ROUNDS) { decodeRound(decoder, file, frames, out, encoding) }
            return (1..REPEATS).map {
                val start = System.nanoTime()
                repeat(MEASURE_ROUNDS) { decodeRound(decoder, file, frames, out, encoding) }
                val elapsed = System.nanoTime() - start
                val framesDecoded = MEASURE_ROUNDS.toLong() * frames.size
                val samplesDecoded = MEASURE_ROUNDS.toLong() * totalSamples
                Timing(
                    frameUs = elapsed / 1000.0 / framesDecoded,
                    realtime = samplesDecoded.toDouble() / (elapsed / 1_000_000_000.0) /
                        config.sampleRate,
                )
            }.minBy { it.frameUs }
        } finally {
            decoder.close()
        }
    }

    private fun decodeRound(
        decoder: FlacNativeDecoder,
        file: ByteArray,
        frames: List<Triple<Int, Int, Int>>,
        out: ByteBuffer,
        encoding: PcmEncoding?,
    ) {
        frames.forEach { (offset, size, _) ->
            decoder.decode(file, offset, size)
            encoding?.let { decoder.writePcm(out, it) }
        }
    }

    private fun audioOffset(file: ByteArray): Int {
        require(file.size > 8 && file[0] == 'f'.code.toByte()) { "不是 FLAC 流" }
        var offset = 4
        while (true) {
            val isLast = (file[offset].toInt() and 0x80) != 0
            val length = ((file[offset + 1].toInt() and 0xFF) shl 16) or
                ((file[offset + 2].toInt() and 0xFF) shl 8) or
                (file[offset + 3].toInt() and 0xFF)
            offset += 4 + length
            if (isLast) return offset
        }
    }

    private fun readAsset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open("audio/$name")
            .use { it.readBytes() }

    private fun outputFile(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return File(context.getExternalFilesDir(null) ?: context.filesDir, REPORT_NAME)
    }

    private fun StringBuilder.line(text: String) {
        append(text).append('\n')
    }

    private fun StringBuilder.row(label: String, timing: Timing) {
        append(
            String.format(
                Locale.ROOT,
                "  %-10s %7.2f µs/帧  %6.1f× 实时",
                label,
                timing.frameUs,
                timing.realtime,
            ),
        ).append('\n')
    }

    private data class Timing(val frameUs: Double, val realtime: Double)

    private companion object {
        /** 覆盖 LPC、Rice 分区、wasted bits 与 32 位侧声道四条主要路径 */
        val CASES = listOf(
            "conformance-lpc.flac",
            "conformance-partitions.flac",
            "conformance-wasted.flac",
            "flac-stereo32-midside.flac",
        )

        const val WARMUP_ROUNDS = 3
        const val MEASURE_ROUNDS = 8
        const val REPEATS = 3
        const val REPORT_NAME = "flac-bench.txt"
    }
}