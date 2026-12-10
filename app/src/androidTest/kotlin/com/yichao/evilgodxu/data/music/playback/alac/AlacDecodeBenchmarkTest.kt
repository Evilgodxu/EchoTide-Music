package com.yichao.evilgodxu.data.music.playback.alac

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.data.music.analysis.AlacFramePcm
import java.io.File
import kotlin.math.abs
import java.util.Locale
import kotlin.math.abs
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Kotlin 与原生解码核的真机对照。
 *
 * 两种核逐轮交替测，频率漂移与温升对两边同等，比值因此稳定；
 * 频率另由旁路线程采样，用于把耗时折成周期数（CPU 时间 × 平均频率），跨调频也可比。
 * 能耗另取整机电流（含屏幕与基带底噪，只作方向性佐证）。
 * 结果写入 external files 下的 alac-bench.txt，便于回读留档。
 */
@RunWith(AndroidJUnit4::class)
class AlacDecodeBenchmarkTest {

    private val config = requireNotNull(AlacSpecificConfig.parse(COOKIE)) { "cookie 应能解析" }

    /** 逐帧定长，两种核读同一批字节，不额外拷贝 */
    private val frames: List<ByteArray> by lazy {
        val all = readAsset(PREFIX_FIXTURE)
        var offset = 0
        FRAME_SIZES.map { size ->
            all.copyOfRange(offset, offset + size).also { offset += size }
        }
    }

    @Test
    fun `两个解码核的耗时与能耗对照`() {
        val report = StringBuilder()
        report.line("夹具：${frames.size} 帧，每帧 ${config.frameLength} 样本 × ${config.channelCount} 声道")

        // JIT 与页缓存先热透，否则首轮会把编译时间算进测量
        warmup(AlacFrameDecoder(config))
        warmup(AlacNativeDecoder(config))

        val decodePair = measurePair(pcm = false)
        val pipelinePair = measurePair(pcm = true)
        report.line("")
        report.line("耗时（$MEASURE_ROUNDS 轮交替 × ${frames.size} 帧，每帧 ${config.frameLength} 样本）")
        (decodePair + pipelinePair).forEach { report.timing(it) }
        report.line(
            String.format(
                Locale.ROOT,
                "  原生相对 Kotlin：解码 %.1f×，解码+PCM %.1f×",
                decodePair[0].frameUs / decodePair[1].frameUs,
                pipelinePair[0].frameUs / pipelinePair[1].frameUs,
            ),
        )

        val powers = listOf(
            sustainedRun("Kotlin", AlacFrameDecoder(config)),
            sustainedRun("原生", AlacNativeDecoder(config)),
        )
        report.line("")
        report.line("满载 ${SUSTAINED_SECONDS}s 的整机功率与吞吐（含屏幕等固定开销，能耗为上限）")
        powers.forEach { report.power(it) }

        val text = report.toString()
        outputFile().writeText(text)
        text.lineSequence().forEach { println("ALAC-BENCH $it") }
    }

    private fun warmup(decoder: AlacCoreDecoder) {
        repeat(WARMUP_ROUNDS) {
            frames.forEach { decoder.decode(it, it.size) }
        }
        decoder.close()
    }

    /** 同一轮内先 Kotlin 后原生，逐轮交替；返回两项与两项带编码的耗时 */
    private fun measurePair(pcm: Boolean): List<Timing> {
        val kotlin = AlacFrameDecoder(config)
        val native = AlacNativeDecoder(config)
        val kotlinPcm = if (pcm) AlacFramePcm(config) else null
        val nativePcm = if (pcm) AlacFramePcm(config) else null

        val freqs = ArrayList<Int>()
        val sampling = AtomicBoolean(true)
        val sampler = frequencySampler(freqs, sampling)

        var kotlinWall = 0L
        var nativeWall = 0L
        repeat(MEASURE_ROUNDS) {
            val kotlinStart = System.nanoTime()
            frames.forEach { frame ->
                kotlin.decode(frame, frame.size)
                kotlinPcm?.encode(kotlin)
            }
            kotlinWall += System.nanoTime() - kotlinStart

            val nativeStart = System.nanoTime()
            frames.forEach { frame ->
                native.decode(frame, frame.size)
                nativePcm?.encode(native)
            }
            nativeWall += System.nanoTime() - nativeStart
        }

        sampling.set(false)
        sampler.join()
        kotlin.close()
        native.close()

        val decodedPerCore = MEASURE_ROUNDS * frames.size
        val freqKhz = synchronized(freqs) { if (freqs.isEmpty()) 0 else freqs.average().toInt() }
        val suffix = if (pcm) "+PCM" else ""
        return listOf(
            Timing("Kotlin$suffix", kotlinWall / 1000.0 / decodedPerCore, freqKhz),
            Timing("原生$suffix", nativeWall / 1000.0 / decodedPerCore, freqKhz),
        )
    }

    private fun frequencySampler(freqs: MutableList<Int>, sampling: AtomicBoolean): Thread {
        val sampler = Thread {
            while (sampling.get()) {
                readFrequency()?.let { synchronized(freqs) { freqs.add(it) } }
                try {
                    Thread.sleep(CURRENT_SAMPLE_INTERVAL_MS)
                } catch (interrupted: InterruptedException) {
                    return@Thread
                }
            }
        }
        sampler.isDaemon = true
        sampler.start()
        return sampler
    }

    /** 连续满载解码，期间另一个线程按固定间隔取整机电流；decoder 为 null 即测空闲底噪 */
    private fun sustainedRun(label: String, decoder: AlacCoreDecoder): Power {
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
            frames.forEach { decoder.decode(it, it.size) }
            decoded += frames.size
        }
        running.set(false)
        sampler.join()
        decoder.close()

        val average = synchronized(samples) {
            if (samples.isEmpty()) null else samples.average()
        }
        return Power(
            label = label,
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

    private fun readFrequency(): Int? = runCatching {
        File("/sys/devices/system/cpu/cpu$PROBE_CPU/cpufreq/scaling_cur_freq").readText().trim().toInt()
    }.getOrNull()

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
        // 周期数＝墙钟×频率，抵消两边调频差异
        val megacycles = timing.frameUs * timing.freqKhz / 1_000_000_000
        append(
            String.format(
                Locale.ROOT,
                "  %-10s %6.1f µs/帧  %5.2f M 周期/帧",
                timing.label,
                timing.frameUs,
                megacycles,
            ),
        ).append('\n')
    }

    private fun StringBuilder.power(power: Power) {
        val milliamps = power.currentMicroAmps?.div(1000.0)
        val watts = if (milliamps != null && power.millivolts != null) {
            abs(milliamps * power.millivolts / 1_000_000)
        } else {
            0.0
        }
        val current = if (milliamps == null) {
            "该机型不提供电流"
        } else {
            String.format(
                Locale.ROOT,
                "%4.0f mA / %.2f W（%d 次采样）",
                milliamps,
                watts,
                power.sampleCount,
            )
        }
        val throughput = if (power.framesPerSecond > 0) {
            String.format(Locale.ROOT, "吞吐 %8.1f 帧/秒", power.framesPerSecond)
        } else {
            "吞吐        —"
        }
        append(
            String.format(
                Locale.ROOT,
                "  %-8s %s  整机 %s",
                power.label,
                throughput,
                current,
            ),
        )
        // 整机功率除以吞吐即每帧能耗；屏幕等固定开销两边相同，只会低估差距
        if (watts > 0 && power.framesPerSecond > 0) {
            append(
                String.format(
                    Locale.ROOT,
                    "  %.2f mJ/帧",
                    watts * 1000 / power.framesPerSecond,
                ),
            )
        }
        append('\n')
    }

    private data class Timing(
        val label: String,
        val frameUs: Double,
        val freqKhz: Int,
    )

    private data class Power(
        val label: String,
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

        /** 中核，读它的调频只为给周期数一个参照 */
        const val PROBE_CPU = 4
        const val WARMUP_ROUNDS = 40
        const val MEASURE_ROUNDS = 200
        const val SUSTAINED_SECONDS = 20
        const val CURRENT_SAMPLE_INTERVAL_MS = 50L
        const val PREFIX_FIXTURE = "alac-frames-prefix.bin"
        const val REPORT_NAME = "alac-bench.txt"
    }
}
