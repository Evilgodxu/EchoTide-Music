package com.yichao.evilgodxu.data.music.playback.mp3

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * MP3 解码核的真机验收。
 *
 * 判定以平台的 `audio/mpeg` 解码器为参照：本核与它对齐后，剩余差异只应来自参照侧
 * 的 16 位量化。夹具覆盖 MPEG-1/2/2.5 三个版本、单/双声道、CBR 与 VBR，以及专门
 * 触发短块窗切换的瞬态素材。
 *
 * 参照侧起点与本核不同（部分解码器先吐一个 Info 帧），故先用互相关求偏移；起播
 * 若干帧还带着编码器的重叠窗历史，比对时跳过。
 */
@RunWith(AndroidJUnit4::class)
class Mp3NativeDecoderTest {

    @Test
    fun `每个夹具与平台解码器逐样本一致`() {
        val failures = FIXTURES.mapNotNull { name ->
            val file = readAsset(name)
            val header = requireNotNull(firstFrame(file)) { "$name 读不出帧头" }
            val reference = runCatching { decodeWithPlatform(name) }.getOrElse {
                return@mapNotNull "$name 平台解码失败：${it.message}"
            }
            val actual = decodeWithNativeFloat(file, header)
            val channels = header.channelCount
            val offset = bestOffset(actual, reference, channels) * channels
            val first = offset + SKIP_FRAMES * samplesPerFrame(header) * channels
            val limit = minOf(actual.size, reference.size + offset)
            if (first >= limit) return@mapNotNull "$name 有效样本不足，偏移 $offset"

            var signal = 0.0
            var noise = 0.0
            var peak = 0.0
            for (index in first until limit) {
                val expected = reference[index - offset]
                val difference = actual[index] - expected
                signal += expected.toDouble() * expected
                noise += difference.toDouble() * difference
                peak = max(peak, abs(difference).toDouble())
            }
            val snr = 10 * log10(signal / noise.coerceAtLeast(1e-30))
            if (snr < MIN_SNR_DB || peak > MAX_PEAK_ERROR) {
                "$name 偏移 $offset 信噪比 ${"%.1f".format(snr)} dB 峰值误差 $peak" +
                    "（阈值 $MIN_SNR_DB dB / $MAX_PEAK_ERROR），共 ${limit - first} 个样本；" +
                    "本核 ${actual.size / channels} 样本，参照 ${reference.size / channels} 样本"
            } else {
                null
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * 逐帧推进：每帧消耗的字节数由内核给出，累加须正好走完整份文件，
     * 每帧样本数是版本决定的定值（MPEG-1 为 1152，MPEG-2/2.5 为 576）。
     */
    @Test
    fun `逐帧推进消费整份文件且样本数正确`() {
        val failures = FIXTURES.mapNotNull { name ->
            val file = readAsset(name)
            val header = requireNotNull(firstFrame(file)) { "$name 读不出帧头" }
            val expected = samplesPerFrame(header)
            var offset = firstFrameOffset(file)
            var frames = 0
            var message: String? = null
            Mp3NativeDecoder(header.sampleRate, header.channelCount).use { decoder ->
                while (offset < file.size && message == null) {
                    try {
                        decoder.decode(file, offset, file.size - offset)
                    } catch (e: RuntimeException) {
                        message = "$name 在偏移 $offset 解码失败：${e.message}"
                        break
                    }
                    when {
                        decoder.sampleCount != expected ->
                            message = "$name 第 $frames 帧样本数 ${decoder.sampleCount}，期望 $expected"
                        decoder.consumedBytes <= 0 ->
                            message = "$name 第 $frames 帧消耗 ${decoder.consumedBytes} 字节"
                        else -> {
                            offset += decoder.consumedBytes
                            frames++
                        }
                    }
                }
            }
            if (message != null) message else if (offset != file.size) {
                "$name 停在 $offset，文件长 ${file.size}"
            } else {
                null
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * media3 适配层：按真实帧边界逐帧喂入，输出须与内核直出一致。
     *
     * [Mp3Decoder] 自建解码线程，`dequeueOutputBuffer()` 取不到只说明还没轮到。
     */
    @Test
    fun `media3 适配层逐帧喂入与内核输出一致`() {
        val name = "mp3-m1-44100-transients.mp3"
        val file = readAsset(name)
        val header = requireNotNull(firstFrame(file)) { "$name 读不出帧头" }
        val expected = decodeWithNativeBytes(file, header, PcmEncoding.INT16)

        val decoder = Mp3Decoder(
            channelCount = header.channelCount,
            sampleRate = header.sampleRate,
            outputEncoding = PcmEncoding.INT16,
            numInputBuffers = 4,
            numOutputBuffers = 4,
            maxInputBufferSize = MAX_FRAME_BYTES,
        )
        val pcm = ByteArrayOutputStream()
        var offset = firstFrameOffset(file)
        var index = 0
        try {
            while (offset < file.size) {
                val consumed = frameLength(file, offset, header)
                val input = requireNotNull(decoder.dequeueInputBuffer()) { "第 $index 帧没有可用输入缓冲" }
                input.ensureSpaceForWrite(consumed)
                val data = requireNotNull(input.data) { "第 $index 帧输入缓冲没有可写区域" }
                data.put(file, offset, consumed)
                data.flip()
                input.timeUs = 0
                decoder.queueInputBuffer(input)

                val output = awaitOutput(decoder, index)
                try {
                    val view = requireNotNull(output.data) { "第 $index 帧没有输出缓冲" }
                    val bytes = ByteArray(view.remaining())
                    view.get(bytes)
                    pcm.write(bytes)
                } finally {
                    output.release()
                }
                offset += consumed
                index++
            }
        } finally {
            decoder.release()
        }

        val actual = pcm.toByteArray()
        assertTrue(
            "适配层输出 ${actual.size} 字节，内核直出 ${expected.size} 字节，" +
                firstDifference(expected, actual),
            expected.contentEquals(actual),
        )
    }

    /** 逐帧解完整份文件，按 [encoding] 写出交错 PCM 字节 */
    private fun decodeWithNativeBytes(
        file: ByteArray,
        header: FrameHeader,
        encoding: PcmEncoding,
    ): ByteArray {
        val pcm = ByteArrayOutputStream()
        val out = ByteBuffer.allocateDirect(
            MAX_FRAME_SAMPLES * header.channelCount * Float.SIZE_BYTES,
        )
        var offset = firstFrameOffset(file)
        Mp3NativeDecoder(header.sampleRate, header.channelCount).use { decoder ->
            while (offset < file.size) {
                try {
                    decoder.decode(file, offset, file.size - offset)
                } catch (e: RuntimeException) {
                    throw IllegalStateException("帧偏移 $offset：${e.message}", e)
                }
                val bytes = ByteArray(decoder.writePcm(out, encoding))
                val view = out.duplicate()
                view.position(0)
                view.get(bytes)
                pcm.write(bytes)
                offset += decoder.consumedBytes
            }
        }
        return pcm.toByteArray()
    }

    private fun decodeWithNativeFloat(file: ByteArray, header: FrameHeader): FloatArray {
        val bytes = decodeWithNativeBytes(file, header, PcmEncoding.FLOAT)
        return ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .let { buffer -> FloatArray(buffer.remaining()).also { buffer.get(it) } }
    }

    /** 用平台的 audio/mpeg 解码器解同一份文件；输出是 16 位整型，转成浮点再比 */
    private fun decodeWithPlatform(name: String): FloatArray {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, name).also { it.writeBytes(readAsset(name)) }
        val extractor = MediaExtractor()
        extractor.setDataSource(file.path)
        val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
            extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) ==
                MediaFormat.MIMETYPE_AUDIO_MPEG
        } ?: error("$name 没有 MP3 轨道")
        extractor.selectTrack(trackIndex)
        val format = extractor.getTrackFormat(trackIndex)

        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_MPEG)
        codec.configure(format, null, null, 0)
        codec.start()

        val samples = ArrayList<Float>()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        try {
            while (!outputDone) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = requireNotNull(codec.getInputBuffer(index))
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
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
            codec.stop()
            codec.release()
            extractor.release()
            file.delete()
        }
        return samples.toFloatArray()
    }

    /** 参照侧与本核的起点差：整份文件上残差最小者，避免周期信号在互相关上取到错位 */
    private fun bestOffset(actual: FloatArray, reference: FloatArray, channels: Int): Int {
        var best = 0
        var bestScore = Double.POSITIVE_INFINITY
        for (offset in 0..MAX_OFFSET) {
            val base = offset * channels
            val limit = minOf(actual.size, reference.size + base)
            if (limit - base < MIN_OVERLAP) break
            var error = 0.0
            var count = 0
            var index = base
            while (index < limit) {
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

    private fun awaitOutput(decoder: Mp3Decoder, frameIndex: Int): SimpleDecoderOutputBuffer {
        val deadline = SystemClock.elapsedRealtime() + OUTPUT_TIMEOUT_MS
        while (true) {
            decoder.dequeueOutputBuffer()?.let { return it }
            if (SystemClock.elapsedRealtime() >= deadline) {
                throw AssertionError("第 $frameIndex 帧在 $OUTPUT_TIMEOUT_MS ms 内没有解出输出")
            }
            Thread.sleep(OUTPUT_POLL_INTERVAL_MS)
        }
    }

    private fun firstDifference(expected: ByteArray, actual: ByteArray): String {
        val limit = minOf(expected.size, actual.size)
        for (index in 0 until limit) {
            if (expected[index] != actual[index]) {
                return "下标 $index 起不一致：期望 ${expected[index]}，实际 ${actual[index]}"
            }
        }
        return if (expected.size == actual.size) "无差异" else "长度不同"
    }

    private fun readAsset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open("audio/$name")
            .use { it.readBytes() }

    /** 首个 0xFFEx 同步字节的位置，挪开可能存在的 ID3 标签 */
    private fun firstFrameOffset(file: ByteArray): Int {
        var offset = 0
        if (file.size > 10 &&
            file[0] == 'I'.code.toByte() &&
            file[1] == 'D'.code.toByte() &&
            file[2] == '3'.code.toByte()
        ) {
            offset = 10 + ((file[6].toInt() and 0x7F) shl 21) +
                ((file[7].toInt() and 0x7F) shl 14) +
                ((file[8].toInt() and 0x7F) shl 7) +
                (file[9].toInt() and 0x7F)
        }
        while (offset + 4 <= file.size) {
            if (file[offset].toInt() and 0xFF == 0xFF && file[offset + 1].toInt() and 0xE0 == 0xE0) {
                return offset
            }
            offset++
        }
        return offset
    }

    private fun firstFrame(file: ByteArray): FrameHeader? {
        var offset = firstFrameOffset(file)
        while (offset + 4 <= file.size) {
            parseHeader(file, offset)?.let { return it }
            offset++
        }
        return null
    }

    private fun parseHeader(file: ByteArray, offset: Int): FrameHeader? {
        val first = file[offset].toInt() and 0xFF
        val second = file[offset + 1].toInt() and 0xFF
        val third = file[offset + 2].toInt() and 0xFF
        if (first != 0xFF || second and 0xE0 != 0xE0) return null
        val versionBits = (second shr 3) and 0x03
        if (versionBits == 1) return null
        if ((second shr 1) and 0x03 != 1) return null
        val bitrateIndex = (third shr 4) and 0x0F
        val rateIndex = (third shr 2) and 0x03
        if (bitrateIndex == 0 || bitrateIndex == 15 || rateIndex == 3) return null
        val version = when (versionBits) {
            3 -> 1
            2 -> 2
            else -> 25
        }
        val sampleRate = when (version) {
            1 -> intArrayOf(44100, 48000, 32000)[rateIndex]
            2 -> intArrayOf(22050, 24000, 16000)[rateIndex]
            else -> intArrayOf(11025, 12000, 8000)[rateIndex]
        }
        val channelCount = if ((file[offset + 3].toInt() shr 6) and 0x03 == 3) 1 else 2
        return FrameHeader(version, sampleRate, channelCount, bitrateIndex)
    }

    /** 帧长按位率算，填充位加一 */
    private fun frameLength(file: ByteArray, offset: Int, header: FrameHeader): Int {
        val bitrate = (if (header.version == 1) BITRATE_MPEG1 else BITRATE_LSF)[header.bitrateIndex]
        val padding = (file[offset + 2].toInt() shr 1) and 0x01
        return (if (header.version == 1) 144 else 72) * bitrate * 1000 / header.sampleRate + padding
    }

    private fun samplesPerFrame(header: FrameHeader): Int = if (header.version == 1) 1152 else 576

    private data class FrameHeader(
        val version: Int,
        val sampleRate: Int,
        val channelCount: Int,
        val bitrateIndex: Int,
    )

    private companion object {
        val FIXTURES = listOf(
            "mp3-m1-44100-transients.mp3",
            "mp3-m1-44100-bass-transient.mp3",
            "mp3-m1-44100-joint-cbr128.mp3",
            "mp3-m1-44100-vbr-v6.mp3",
            "mp3-m1-48000-stereo-cbr320.mp3",
            "mp3-m1-32000-mono-cbr32.mp3",
            "mp3-m2-22050-stereo-cbr64.mp3",
            "mp3-m2-24000-mono-cbr48.mp3",
            "mp3-m25-11025-stereo-cbr32.mp3",
            "mp3-m25-8000-mono-cbr16.mp3",
            "mp3-gapless.mp3",
        )

        val BITRATE_MPEG1 = intArrayOf(
            0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0,
        )
        val BITRATE_LSF = intArrayOf(
            0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0,
        )

        const val MAX_FRAME_SAMPLES = 1152
        const val MAX_FRAME_BYTES = 1441
        const val TIMEOUT_US = 10_000L
        const val OUTPUT_TIMEOUT_MS = 5_000L
        const val OUTPUT_POLL_INTERVAL_MS = 1L
        const val PROBE_SAMPLES = 4096
        const val MAX_OFFSET = 4096

        /** 偏移搜索时残差的分母不能太小，否则会偏向重叠极短的候选 */
        const val MIN_OVERLAP = 8192
        const val STRIDE = 4

        /** 起播若干帧带着编码器的重叠窗历史，与参照侧本就不同 */
        const val SKIP_FRAMES = 3

        /** 参照侧是 16 位整型，量化噪声就在地板上；阈值只用来抓结构性错误 */
        const val MIN_SNR_DB = 60.0
        const val MAX_PEAK_ERROR = 5e-3f
    }
}
