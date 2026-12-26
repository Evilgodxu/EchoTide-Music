package com.yichao.evilgodxu.core.audio

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.alac.AlacNativeDecoder
import com.yichao.evilgodxu.core.audio.alac.AlacSpecificConfig
import com.yichao.evilgodxu.core.audio.codec.PcmEncoding
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 解码核的真机耗时与能耗标尺，不做断言，只出报告。
 *
 * 三条口径分别对应三处调用：只解帧、播放路径（写整型 PCM）、分析路径（写浮点 PCM）。
 * 整机电流只作方向性佐证（含屏幕与基带底噪）。报告写到 external files 下的 alac-bench.txt。
 */
@RunWith(AndroidJUnit4::class)
class AlacDecodeBenchmarkTest {

    private val config = requireNotNull(AlacSpecificConfig.parse(COOKIE)) { "cookie 应能解析" }

    /** 逐帧定长，不额外拷贝 */
    private val frames: List<ByteArray> by lazy {
        val all = readAsset(PREFIX_FIXTURE)
        var offset = 0
        FRAME_SIZES.map { size ->
            all.copyOfRange(offset, offset + size).also { offset += size }
        }
    }

    @Test
    fun `解码核的耗时与能耗`() {
        val report = StringBuilder()
        report.line("夹具：${frames.size} 帧，每帧 ${config.frameLength} 样本 × ${config.channelCount} 声道")

        val out = ByteBuffer.allocateDirect(config.frameLength * config.channelCount * Float.SIZE_BYTES)
        AlacNativeDecoder(config).use { decoder -> repeat(WARMUP_ROUNDS) { decoder.decodeOnly(frames, out, null) } }

        val rows = listOf(
            measure("只解帧", PcmEncoding.INT32, writePcm = false),
            measure("解帧+INT32", PcmEncoding.INT32, writePcm = true),
            measure("解帧+FLOAT", PcmEncoding.FLOAT, writePcm = true),
        )
        report.line("")
        report.line("耗时（$MEASURE_ROUNDS 轮 × ${frames.size} 帧）")
        rows.forEach { report.timing(it) }

        val power = sustainedRun(AlacNativeDecoder(config), PcmEncoding.FLOAT)
        report.line("")
        report.line("满载 ${SUSTAINED_SECONDS}s 的整机功率与吞吐（含屏幕等固定开销，能耗为上限）")
        report.power(power)

        val text = report.toString()
        outputFile().writeText(text)
        text.lineSequence().forEach { println("ALAC-BENCH $it") }
    }

    private fun AlacNativeDecoder.decodeOnly(
        frames: List<ByteArray>,
        out: ByteBuffer,
        encoding: PcmEncoding?,
    ) {
        frames.forEach { frame ->
            decode(frame, frame.size)
            encoding?.let { writePcm(out, it) }
        }
    }

    /** 单核满载的墙钟；writePcm 为假即只解帧 */
    private fun measure(label: String, encoding: PcmEncoding, writePcm: Boolean): Timing {
        val decoder = AlacNativeDecoder(config)
        val out = ByteBuffer.allocateDirect(
            config.frameLength * config.channelCount * Float.SIZE_BYTES,
        )
        val decoded = MEASURE_ROUNDS * frames.size
        var elapsed = 0L
        repeat(MEASURE_ROUNDS) {
            val roundStart = System.nanoTime()
            decoder.decodeOnly(frames, out, if (writePcm) encoding else null)
            elapsed += System.nanoTime() - roundStart
        }
        decoder.close()
        return Timing(label, elapsed / 1000.0 / decoded)
    }

    /** 连续满载解码并写浮点 PCM，期间另一个线程按固定间隔取整机电流 */
    private fun sustainedRun(decoder: AlacNativeDecoder, encoding: PcmEncoding): Power {
        val out = ByteBuffer.allocateDirect(
            config.frameLength * config.channelCount * Float.SIZE_BYTES,
        )
        val samples = ArrayList<Int>()
        val running = AtomicBoolean(true)
        val sampler = Thread {
            while (running.get()) {
                currentNowMicroAmps()?.let { synchronized(samples) { samples.add(it) } }
                try {
                    Thread.sleep(CURRENT_SAMPLE_INTERVAL_MS)
                } catch (interrupted: InterruptedException) {
                    return@Thread
                }
            }
        }
        sampler.isDaemon = true
        sampler.start()

        var decoded = 0L
        val deadline = System.nanoTime() + SUSTAINED_SECONDS * 1_000_000_000L
        while (System.nanoTime() < deadline) {
            frames.forEach { frame ->
                decoder.decode(frame, frame.size)
                decoder.writePcm(out, encoding)
            }
            decoded += frames.size
        }
        running.set(false)
        sampler.join()
        decoder.close()

        val average = synchronized(samples) {
            if (samples.isEmpty()) null else samples.average()
        }
        return Power(
            framesPerSecond = decoded.toDouble() / SUSTAINED_SECONDS,
            currentMicroAmps = average,
            sampleCount = samples.size,
            millivolts = voltageMillivolts(),
        )
    }

    private fun currentNowMicroAmps(): Int? {
        val battery = targetContext().getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val value = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        // 部分机型不实现该属性，返回 0
        return value.takeIf { it != 0 && it != Int.MIN_VALUE }
    }

    private fun voltageMillivolts(): Int? {
        val status = targetContext().registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val value = status?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        return value.takeIf { it > 0 }
    }

    private fun readAsset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open("audio/$name")
            .use { it.readBytes() }

    private fun targetContext(): Context =
        InstrumentationRegistry.getInstrumentation().targetContext

    private fun outputFile(): File {
        val context = targetContext()
        return File(context.getExternalFilesDir(null) ?: context.filesDir, REPORT_NAME)
    }

    private fun StringBuilder.line(text: String) {
        append(text).append('\n')
    }

    private fun StringBuilder.timing(timing: Timing) {
        append(String.format(Locale.ROOT, "  %-12s %6.1f µs/帧", timing.label, timing.frameUs))
            .append('\n')
    }

    private fun StringBuilder.power(power: Power) {
        val milliamps = power.currentMicroAmps?.div(1000.0)
        val watts = if (milliamps != null && power.millivolts != null) {
            kotlin.math.abs(milliamps * power.millivolts / 1_000_000)
        } else {
            0.0
        }
        val current = if (milliamps == null) {
            "该机型不提供电流"
        } else {
            String.format(Locale.ROOT, "%4.0f mA / %.2f W（%d 次采样）", milliamps, watts, power.sampleCount)
        }
        val energy = if (watts > 0 && power.framesPerSecond > 0) {
            String.format(Locale.ROOT, "  %.2f mJ/帧", watts * 1000 / power.framesPerSecond)
        } else {
            ""
        }
        append(
            String.format(
                Locale.ROOT,
                "  吞吐 %8.1f 帧/秒  整机 %s%s",
                power.framesPerSecond,
                current,
                energy,
            ),
        ).append('\n')
    }

    private data class Timing(val label: String, val frameUs: Double)

    private data class Power(
        val framesPerSecond: Double,
        val currentMicroAmps: Double?,
        val sampleCount: Int,
        val millivolts: Int?,
    )

    private companion object {
        val COOKIE: ByteArray =
            "000010000018280a0e0200ff000060040046500000017700".chunked(2)
                .map { it.toInt(16).toByte() }
                .toByteArray()

        val FRAME_SIZES =
            intArrayOf(8224, 8224, 8224, 8237, 8224, 8224, 12655, 16767, 15671, 15260, 15049, 15187, 16175, 17149)

        const val WARMUP_ROUNDS = 40
        const val MEASURE_ROUNDS = 200
        const val SUSTAINED_SECONDS = 20
        const val CURRENT_SAMPLE_INTERVAL_MS = 50L
        const val PREFIX_FIXTURE = "alac-frames-prefix.bin"
        const val REPORT_NAME = "alac-bench.txt"
    }
}