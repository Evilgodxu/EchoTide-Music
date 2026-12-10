package com.yichao.evilgodxu.data.music.playback.aac

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.log10
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 自研 AAC-LC 解码核与安卓平台解码器的逐样本对照。
 *
 * 平台解码器（`c2.android.aac.decoder`）对 AAC-LC 是逐样本可比的，故以它当裁判：
 * 稳态逐样本一致（1e-4 满幅以内）才算通过。第 0、1 帧是起播过渡，平台与本核的窗口历史
 * 起点不同，不计入比较。
 */
@RunWith(AndroidJUnit4::class)
class AacPlatformCompareTest {

    private val sampleRates = intArrayOf(
        96000, 88200, 64000, 48000, 44100, 32000, 24000,
        22050, 16000, 12000, 11025, 8000, 7350,
    )

    @Test
    fun `与平台解码器逐样本对照`() {
        for (name in listOf("aac-lc-mono48.aac", "aac-lc-stereo44.aac")) {
            val ours = decodeOurs(name)
            val platform = decodePlatform(name)
            val count = minOf(ours.size, platform.size)
            var steadyMax = 0.0
            var worstFrame = -1
            var worstMax = 0.0
            var energy = 0.0
            var noise = 0.0
            val frames = count / 1024
            for (frame in 0 until frames) {
                var frameMax = 0.0
                for (i in 0 until 1024) {
                    val index = frame * 1024 + i
                    val a = platform[index].toDouble()
                    val b = ours[index].toDouble()
                    frameMax = maxOf(frameMax, abs(a - b))
                    energy += a * a
                    noise += (a - b) * (a - b)
                }
                if (frameMax > worstMax) {
                    worstMax = frameMax
                    worstFrame = frame
                }
                if (frame > 1 && frameMax > steadyMax) steadyMax = frameMax
            }
            val snr = if (noise == 0.0) 999.0 else 10.0 * log10(energy / noise)
            println(
                "[$name] 帧数=$frames 稳态最大差=${"%.6f".format(steadyMax)}（满幅 1.0）" +
                    " 最差帧 $worstFrame（${"%.6f".format(worstMax)}）SNR=${"%.1f".format(snr)} dB" +
                    " 样本数 我们=${ours.size} 平台=${platform.size}",
            )
            assertTrue("$name 稳态最大差 $steadyMax 超过 1e-4", steadyMax <= 1e-4)
        }
    }

    private fun decodeOurs(name: String): FloatArray {
        val aac = readAsset(name)
        val frames = adtsFrames(aac)
        val first = frames.first()
        val config = AacSpecificConfig(
            sampleRate = sampleRates[first.rateIndex],
            channelCount = first.channelCount,
        )
        val out = FloatArray(frames.size * 1024 * config.channelCount)
        var written = 0
        AacNativeDecoder(config).use { decoder ->
            val pcm = ByteBuffer.allocateDirect(config.channelCount * 4 * 1024)
            for (frame in frames) {
                decoder.decode(aac, frame.offset, frame.length)
                pcm.clear()
                val bytes = decoder.writePcm(pcm, PcmEncoding.FLOAT)
                val floats = pcm.duplicate().apply { position(0); limit(bytes) }.asFloatBuffer()
                while (floats.hasRemaining()) out[written++] = floats.get()
            }
        }
        return out.copyOf(written)
    }

    private fun decodePlatform(name: String): FloatArray {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(instrumentation.targetContext.cacheDir, name).apply { writeBytes(readAsset(name)) }
        val extractor = MediaExtractor()
        extractor.setDataSource(file.absolutePath)
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        format.setInteger(MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_FLOAT)
        codec.configure(format, null, null, 0)
        codec.start()
        val samples = ArrayList<Float>()
        val formatLines = ArrayList<String>()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        while (!outputDone) {
            if (!inputDone) {
                val index = codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    val buffer = codec.getInputBuffer(index)!!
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
            val index = codec.dequeueOutputBuffer(info, 10_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                formatLines += "输出格式=" + codec.outputFormat
            }
            if (index >= 0) {
                if (info.size > 0) {
                    val buffer = codec.getOutputBuffer(index)!!
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    val floats = buffer.asFloatBuffer()
                    val chunk = FloatArray(floats.remaining())
                    floats.get(chunk)
                    for (value in chunk) samples.add(value)
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
            }
        }
        codec.stop()
        codec.release()
        extractor.release()
        file.delete()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.getExternalFilesDir(null), "aac-platform-format.txt")
            .writeText(formatLines.joinToString("\n"))
        return samples.toFloatArray()
    }

    private data class AdtsFrame(val offset: Int, val length: Int, val rateIndex: Int, val channelCount: Int)

    private fun adtsFrames(data: ByteArray): List<AdtsFrame> {
        val frames = mutableListOf<AdtsFrame>()
        var offset = 0
        while (offset + 7 <= data.size) {
            if ((data[offset].toInt() and 0xFF) != 0xFF) break
            val header1 = data[offset + 1].toInt() and 0xFF
            val header2 = data[offset + 2].toInt() and 0xFF
            val header3 = data[offset + 3].toInt() and 0xFF
            val header4 = data[offset + 4].toInt() and 0xFF
            val header5 = data[offset + 5].toInt() and 0xFF
            val rateIndex = (header2 shr 2) and 0x0F
            val channelCount = ((header2 and 0x01) shl 2) or ((header3 shr 6) and 0x03)
            val frameLength = ((header3 and 0x03) shl 11) or (header4 shl 3) or (header5 shr 5)
            val headerLength = if (header1 and 0x01 != 0) 7 else 9
            require(frameLength > headerLength) { "ADTS 帧长度 $frameLength" }
            frames += AdtsFrame(offset + headerLength, frameLength - headerLength, rateIndex, channelCount)
            offset += frameLength
        }
        return frames
    }

    private fun readAsset(name: String): ByteArray {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        return assets.open("audio/$name").use { it.readBytes() }
    }
}
