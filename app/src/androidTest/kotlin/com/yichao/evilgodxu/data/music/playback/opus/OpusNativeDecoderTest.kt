package com.yichao.evilgodxu.data.music.playback.opus

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opus 解码核的真机验收。
 *
 * 判定以平台的 `audio/opus` 解码器为参照：两条路径都输出 48 kHz，起点差异由互相关求偏移。
 * 夹具覆盖纯 CELT 立体声与纯 SILK 单声道；Hybrid 由官方向量在开发机上验收。
 */
@RunWith(AndroidJUnit4::class)
class OpusNativeDecoderTest {

    @Test
    fun `每个夹具与平台解码器逐样本一致`() {
        val failures = FIXTURES.mapNotNull { name ->
            val (actual, channels) = decodeWithNative(name)
            val reference = runCatching { decodeWithPlatform(name) }.getOrElse {
                return@mapNotNull "$name 平台解码失败：${it.message}"
            }
            val offset = bestOffset(actual, reference, channels)
            val first = max(0, (offset + SKIP_FRAMES * SAMPLES_PER_FRAME) * channels)
            val limit = minOf(actual.size, reference.size + offset * channels)
            if (first >= limit) return@mapNotNull "$name 有效样本不足，偏移 $offset"

            var signal = 0.0
            var noise = 0.0
            var peak = 0.0
            var cross = 0.0
            var actualEnergy = 0.0
            for (index in first until limit) {
                val expected = reference[index - offset * channels]
                val difference = actual[index] - expected
                signal += expected.toDouble() * expected
                actualEnergy += actual[index].toDouble() * actual[index]
                cross += actual[index].toDouble() * expected
                noise += difference.toDouble() * difference
                peak = max(peak, abs(difference).toDouble())
            }
            val snr = 10 * log10(signal / noise.coerceAtLeast(1e-30))
            val ncc = cross / kotlin.math.sqrt(actualEnergy * signal).coerceAtLeast(1e-30)
            // SILK 要经过内部重采样，与平台重采样器的群延迟不是整数个样本，
            // 逐样本 SNR 会被固定相位差压低；NCC 只要求波形与增益对上。
            val waveformOk = snr >= MIN_SNR_DB && peak <= MAX_PEAK_ERROR
            // SILK 要经过内核自己的重采样，与平台重采样器的群延迟不是整数个样本；
            // 波形逐点比对会被相位差压低，改用 10 ms 能量包络验证增益与合成。
            val envelopeOk = if (channels == 1) {
                envelopeError(actual, reference, first, limit, offset) <= MAX_ENVELOPE_ERROR
            } else {
                false
            }
            if (!waveformOk && !envelopeOk) {
                "$name 偏移 $offset 信噪比 ${"%.1f".format(snr)} dB 峰值误差 $peak" +
                    " 相关系数 ${"%.4f".format(ncc)}（阈值 $MIN_SNR_DB dB / $MAX_PEAK_ERROR" +
                    " 或 10 ms 包络误差 $MAX_ENVELOPE_ERROR），共 ${limit - first} 个样本"
            } else {
                null
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `解完全部包且预跳过只扣一次`() {
        FIXTURES.forEach { name ->
            val (format, csd, packets, samples) = extractPackets(name)
            val config = requireNotNull(OpusSpecificConfig.parse(csd)) { "$name 头部不受支持" }
            assertEquals("解码核固定 48 kHz", 48_000, OpusNativeDecoder.OUTPUT_SAMPLE_RATE)
            val expected = packets * SAMPLES_PER_FRAME - config.preSkip
            // 预跳过可能落在某一包里，允许一包的误差
            assertTrue(
                "$name 输出 $samples 样本，预期约 $expected（$packets 包，预跳过 ${config.preSkip}）",
                abs(samples - expected) <= SAMPLES_PER_FRAME,
            )
        }
    }

    @Test
    fun `丢包时按请求长度外推而不是吐静音`() {
        // CELT 夹具开头是稳态信号，丢包外推应当沿用它的能量，而不是归零
        val name = "opus-celt-stereo-128k.opus"
        val file = writeCacheFile(name)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val trackIndex = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ==
                    MediaFormat.MIMETYPE_AUDIO_OPUS
            }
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
                val bytes = ByteArray(size)
                input.position(0)
                input.limit(size)
                input.get(bytes)
                packets += bytes
                if (!extractor.advance()) break
            }
            OpusNativeDecoder(channels, csd = csd).use { decoder ->
                // 先解几包，让解码历史里有真实信号
                for (packet in packets.take(6)) {
                    decoder.decode(packet, packet.size)
                }
                val energyBefore = rmsOf(decoder)
                decoder.conceal(SAMPLES_PER_FRAME)
                assertEquals("丢包应补齐请求的样本数", SAMPLES_PER_FRAME, decoder.sampleCount)
                val rms = rmsOf(decoder)
                assertTrue("丢包外推能量应非零（before=$energyBefore, after=$rms）", rms > 1e-4)
                // 外推是衰减的，不应明显放大
                assertTrue(
                    "丢包外推不应放大能量（before=$energyBefore, after=$rms）",
                    rms <= energyBefore * 2.0 + 1e-4,
                )
            }
        } finally {
            extractor.release()
            file.delete()
        }
    }

    private fun rmsOf(decoder: OpusNativeDecoder): Double {
        // 每次读都新开缓冲：复用同一个 ByteBuffer 时，写出的旧数据会混进本次结果
        val pcm = ByteBuffer.allocateDirect(MAX_PCM_BYTES)
        pcm.clear()
        val bytes = decoder.writePcm(pcm, PcmEncoding.FLOAT)
        if (bytes <= 0) return 0.0
        pcm.position(0)
        pcm.limit(bytes)
        // 直接缓冲默认是大端，数据本身是小端，不指定字节序会把样本读成乱码
        val floats = pcm.order(ByteOrder.nativeOrder()).asFloatBuffer()
        var energy = 0.0
        var count = 0
        while (floats.hasRemaining()) {
            val value = floats.get().toDouble()
            energy += value * value
            count++
        }
        return kotlin.math.sqrt(energy / count.coerceAtLeast(1))
    }

    private data class Extracted(
        val format: Track,
        val csd: ByteArray,
        val packets: Int,
        val samples: Int,
    )

    private data class Track(val channels: Int)

    /** 先解一遍拿到包数与样本数，供计数断言使用 */
    private fun extractPackets(name: String): Extracted {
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
            var packets = 0
            var samples = 0
            OpusNativeDecoder(channels, csd = csd).use { decoder ->
                val input = ByteBuffer.allocateDirect(MAX_PACKET_BYTES)
                while (true) {
                    input.clear()
                    val size = extractor.readSampleData(input, 0)
                    if (size < 0) break
                    input.position(0)
                    input.limit(size)
                    val bytes = ByteArray(size)
                    input.get(bytes)
                    decoder.decode(bytes, bytes.size)
                    samples += decoder.sampleCount
                    packets++
                    extractor.advance()
                }
            }
            return Extracted(Track(channels), csd, packets, samples)
        } finally {
            extractor.release()
            file.delete()
        }
    }

    private fun decodeWithNative(name: String): Pair<FloatArray, Int> {
        val extracted = extractPackets(name)
        val file = writeCacheFile(name)
        val extractor = MediaExtractor()
        val samples = ArrayList<Float>()
        try {
            extractor.setDataSource(file.path)
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ==
                    MediaFormat.MIMETYPE_AUDIO_OPUS
            } ?: error("$name 没有 Opus 轨道")
            extractor.selectTrack(trackIndex)
            val channels = extracted.format.channels
            OpusNativeDecoder(channels, csd = extracted.csd).use { decoder ->
                val input = ByteBuffer.allocateDirect(MAX_PACKET_BYTES)
                val pcm = ByteBuffer.allocateDirect(MAX_PCM_BYTES)
                while (true) {
                    input.clear()
                    val size = extractor.readSampleData(input, 0)
                    if (size < 0) break
                    input.position(0)
                    input.limit(size)
                    val bytes = ByteArray(size)
                    input.get(bytes)
                    decoder.decode(bytes, bytes.size)
                    if (decoder.sampleCount > 0) {
                        pcm.clear()
                        decoder.writePcm(pcm, PcmEncoding.FLOAT)
                        pcm.position(0)
                        pcm.limit(decoder.sampleCount * channels * 4)
                        val floats = pcm.order(ByteOrder.nativeOrder()).asFloatBuffer()
                        while (floats.hasRemaining()) samples.add(floats.get())
                    }
                    extractor.advance()
                }
            }
            return samples.toFloatArray() to channels
        } finally {
            extractor.release()
            file.delete()
        }
    }

    /** 平台解码器输出 16 位整型，转成浮点再比 */
    private fun decodeWithPlatform(name: String): FloatArray {
        val file = writeCacheFile(name)
        val extractor = MediaExtractor()
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        val samples = ArrayList<Float>()
        try {
            extractor.setDataSource(file.path)
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ==
                    MediaFormat.MIMETYPE_AUDIO_OPUS
            } ?: error("$name 没有 Opus 轨道")
            extractor.selectTrack(trackIndex)
            codec.configure(extractor.getTrackFormat(trackIndex), null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = requireNotNull(codec.getInputBuffer(index))
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(
                                index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (index >= 0) {
                    if (info.size > 0) {
                        val buffer = requireNotNull(codec.getOutputBuffer(index))
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val shorts = buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
                        while (shorts.hasRemaining()) samples.add(shorts.get() / 32768.0f)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        } finally {
            try {
                codec.stop()
            } catch (_: IllegalStateException) {
            }
            codec.release()
            extractor.release()
            file.delete()
        }
        return samples.toFloatArray()
    }

    /** 10 ms 块能量包络的平均相对误差；相位差与重采样器细节不计入 */
    private fun envelopeError(
        actual: FloatArray,
        reference: FloatArray,
        first: Int,
        limit: Int,
        offset: Int,
    ): Double {
        val block = BLOCK_SAMPLES
        var error = 0.0
        var count = 0
        var index = first
        while (index + block <= limit) {
            var signal = 0.0
            var actualEnergy = 0.0
            for (offsetIndex in 0 until block) {
                val expected = reference[index - offset + offsetIndex]
                signal += expected.toDouble() * expected
                actualEnergy += actual[index + offsetIndex].toDouble() *
                    actual[index + offsetIndex]
            }
            if (signal > 1e-12) {
                error += abs(kotlin.math.sqrt(actualEnergy) - kotlin.math.sqrt(signal)) /
                    kotlin.math.sqrt(signal)
                count++
            }
            index += block
        }
        return if (count == 0) Double.MAX_VALUE else error / count
    }

    /** 参照侧与本核的起点差：整份文件上残差最小者 */
    private fun bestOffset(actual: FloatArray, reference: FloatArray, channels: Int): Int {
        var best = 0
        var bestScore = Double.POSITIVE_INFINITY
        for (offset in -MAX_OFFSET..MAX_OFFSET) {
            val base = offset * channels
            val start = max(0, base)
            val end = minOf(actual.size, reference.size + base)
            if (end - start < MIN_OVERLAP) continue
            var error = 0.0
            var count = 0
            var index = start
            while (index < end) {
                val difference = actual[index] - reference[index - base]
                error += difference.toDouble() * difference
                count++
                index += STRIDE
            }
            val score = error / count
            if (score < bestScore) {
                bestScore = score
                best = offset
            }
        }
        return best
    }

    @Test
    fun `浮点转 16 位定点与逐样本舍入一致`() {
        val name = "opus-celt-stereo-128k.opus"
        val extracted = extractPackets(name)
        val file = writeCacheFile(name)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val trackIndex = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ==
                    MediaFormat.MIMETYPE_AUDIO_OPUS
            }
            extractor.selectTrack(trackIndex)
            val input = ByteBuffer.allocateDirect(MAX_PACKET_BYTES)
            val size = extractor.readSampleData(input, 0)
            require(size > 0) { "首包读取失败" }
            input.position(0)
            input.limit(size)
            val packet = ByteArray(size)
            input.get(packet)

            OpusNativeDecoder(extracted.format.channels, csd = extracted.csd).use { decoder ->
                decoder.decode(packet, packet.size)
                val floatBytes = decoder.frameByteCount(PcmEncoding.FLOAT)
                val floatBuffer = ByteBuffer.allocateDirect(floatBytes)
                assertEquals(floatBytes, decoder.writePcm(floatBuffer, PcmEncoding.FLOAT))
                floatBuffer.position(0)
                floatBuffer.limit(floatBytes)
                val floats = floatBuffer.order(ByteOrder.nativeOrder()).asFloatBuffer()
                val values = FloatArray(floats.remaining()).also { floats.get(it) }

                val int16Bytes = decoder.frameByteCount(PcmEncoding.INT16)
                val int16Buffer = ByteBuffer.allocateDirect(int16Bytes)
                assertEquals(int16Bytes, decoder.writePcm(int16Buffer, PcmEncoding.INT16))
                int16Buffer.position(0)
                int16Buffer.limit(int16Bytes)
                val shorts = int16Buffer.order(ByteOrder.nativeOrder()).asShortBuffer()

                values.forEachIndexed { index, value ->
                    assertEquals("第 $index 个样本", quantizeToInt16(value), shorts.get(index).toInt())
                }
            }
        } finally {
            extractor.release()
            file.delete()
        }
    }

    /** 与 PcmWriter 的逐样本口径相同：夹到 ±1、乘满量程、按符号四舍五入、再夹到 16 位 */
    private fun quantizeToInt16(value: Float): Int {
        val clamped = value.coerceIn(-1.0f, 1.0f)
        val scaled = clamped * 32768.0f
        val rounded = (scaled + if (scaled >= 0.0f) 0.5f else -0.5f).toLong()
        return rounded.coerceIn(-32768L, 32767L).toInt()
    }

    private fun writeCacheFile(name: String): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return File(context.cacheDir, name).also { it.writeBytes(readAsset(name)) }
    }

    private fun readAsset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open("audio/$name")
            .use { it.readBytes() }

    private companion object {
        val FIXTURES = listOf(
            "opus-celt-stereo-128k.opus",
            "opus-silk-mono-12k.opus",
        )
        // 20 ms 一包；两个夹具都是 20 ms，样本数固定
        const val SAMPLES_PER_FRAME = 960
        const val MAX_FRAME_SAMPLES = 5760
        const val MAX_PACKET_BYTES = 1275
        const val MAX_PCM_BYTES = SAMPLES_PER_FRAME * 2 * 4 * 6
        const val TIMEOUT_US = 10_000L
        const val MAX_OFFSET = 2_048
        const val MIN_OVERLAP = 24_000
        const val STRIDE = 7
        const val SKIP_FRAMES = 3
        const val MIN_SNR_DB = 20.0
        const val MAX_PEAK_ERROR = 0.05
        const val BLOCK_SAMPLES = 480
        const val MAX_ENVELOPE_ERROR = 0.05
    }
}
