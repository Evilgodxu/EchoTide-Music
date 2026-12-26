package com.yichao.evilgodxu.core.audio

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.codec.PcmEncoding
import com.yichao.evilgodxu.core.audio.opus.OpusNativeDecoder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * RFC 8251（Opus 更新规范）官方向量的真机验收。
 *
 * 向量与参考 PCM 体积较大，不随仓库发布；放在外部文件目录的 bench/opus 下，缺失时跳过。
 * 传入 instrumentation 参数 opusDump=true 时把本核输出写成 16 位 PCM，供官方 opus_compare
 * 做符合性判定。
 */
@RunWith(AndroidJUnit4::class)
class OpusRfc8251Test {

    @Test
    fun `官方 RFC8251 向量逐样本接近参考输出`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val vectorDir = File(context.getExternalFilesDir(null), "bench/opus")
        val vectorNumbers = (1..12).filter { File(vectorDir, "testvector%02d.bit".format(it)).isFile }
        if (vectorNumbers.isEmpty()) {
            println("OPUS-VECTOR 缺少 bench/opus/testvectorXX.bit，跳过")
            return
        }
        val dump = InstrumentationRegistry.getArguments().getString("opusDump") == "true"
        val report = StringBuilder()
        report.append("RFC 8251 官方向量：").append(vectorNumbers.size).append(" 个\n")
        val failures = mutableListOf<String>()
        for (number in vectorNumbers) {
            val name = "testvector%02d".format(number)
            val bitFile = File(vectorDir, "$name.bit")
            val packets = readBitPackets(bitFile)
            val refDec = readReference(File(vectorDir, "$name.dec"))
            val refMDec = readReference(File(vectorDir, "${name}m.dec"))
            assertEquals("$name .dec 长度", refDec.size, refMDec.size)
            for (channels in 1..2) {
                val outFile = if (dump) {
                    val dir = File(context.getExternalFilesDir(null), "bench/opus-out")
                    dir.mkdirs()
                    File(dir, "${name}-${if (channels == 1) "mono" else "stereo"}.pcm")
                } else {
                    null
                }
                val actual = runCatching { decodeVector(packets, channels, outFile) }.getOrElse {
                    failures += "$name ch=$channels 解码失败：${it.message}"
                    continue
                }
                val frames = refDec.size / 2
                if (frames * channels != actual.size) {
                    val line = "$name ch=$channels 样本数 ${actual.size}，期望 ${frames * channels}"
                    report.append(line).append('\n')
                    failures += line
                    continue
                }
                val statsDec = compareWithReference(actual, refDec, channels)
                val statsM = compareWithReference(actual, refMDec, channels)
                val best = if (statsM.snrDb > statsDec.snrDb) statsM else statsDec
                val line = String.format(
                    Locale.ROOT,
                    "%s ch=%d  bestSNR=%6.2f dB  maxErr=%5d  dec=%6.2f  m=%6.2f  %s",
                    name,
                    channels,
                    best.snrDb,
                    best.maxAbsError,
                    statsDec.snrDb,
                    statsM.snrDb,
                    if (statsM.snrDb > statsDec.snrDb) "m" else "",
                )
                report.append(line).append('\n')
                if (best.snrDb < MIN_SNR_DB || best.maxAbsError > MAX_ABS_ERROR) {
                    failures += line
                }
            }
        }
        val text = report.toString()
        println(text)
        val reportFile = File(context.getExternalFilesDir(null), "opus-vector.txt")
        reportFile.writeText(text)
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `带填充的单帧包与无填充解码一致`() {
        val (csd, packet) = firstOpusPacket()
        val toc = packet[0].toInt() and 0xFF
        // 同一帧改成 code 3 单帧并补两字节填充，TOC 的配置与声道位不变
        val padded = byteArrayOf(((toc and 0xFC) or 3).toByte(), 0x41, 0x02) +
            packet.copyOfRange(1, packet.size) + byteArrayOf(0, 0)
        val plain = decodeSinglePacket(csd, packet)
        val withPadding = decodeSinglePacket(csd, padded)
        assertTrue("解码样本数应一致", plain.isNotEmpty())
        assertEquals(plain.size, withPadding.size)
        assertTrue("填充不应改变 PCM", plain.contentEquals(withPadding))
    }

    @Test
    fun `超大填充包按非法包拒绝且不会越界读`() {
        // 约 8.6 MB 的 255 填充计数，旧实现用 int32 累加填充长度会溢出
        val packet = ByteArray(PADDING_BYTES).also { bytes ->
            bytes[0] = ((16 shl 3) or 3).toByte()
            bytes[1] = 0x41
            for (index in 2 until bytes.size) bytes[index] = 0xFF.toByte()
            bytes[bytes.size - 1] = 0
        }
        val csd = opusHead(channels = 1)
        OpusNativeDecoder(1, csd = csd).use { decoder ->
            assertThrows(IllegalArgumentException::class.java) {
                decoder.decode(packet, packet.size)
            }
        }
    }

    private fun firstOpusPacket(): Pair<ByteArray, ByteArray> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "opus-padding-source.opus")
        InstrumentationRegistry.getInstrumentation().context.assets
            .open("audio/opus-celt-stereo-128k.opus").use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ==
                    MediaFormat.MIMETYPE_AUDIO_OPUS
            }
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val csd = requireNotNull(format.getByteBuffer("csd-0")) {
                "缺少 OpusHead"
            }.let { buffer -> ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) } }
            val input = ByteBuffer.allocateDirect(MAX_PACKET_BYTES)
            val size = extractor.readSampleData(input, 0)
            require(size > 0) { "首包读取失败" }
            input.position(0)
            input.limit(size)
            val packet = ByteArray(size)
            input.get(packet)
            return csd to packet
        } finally {
            extractor.release()
            file.delete()
        }
    }

    private fun decodeSinglePacket(csd: ByteArray, packet: ByteArray): ByteArray {
        val buffer = ByteBuffer.allocateDirect(MAX_PCM_BYTES)
        OpusNativeDecoder(2, csd = csd).use { decoder ->
            decoder.decode(packet, packet.size)
            val bytes = decoder.writePcm(buffer, PcmEncoding.INT16)
            buffer.position(0)
            buffer.limit(bytes)
            return ByteArray(bytes).also { buffer.get(it) }
        }
    }

    private fun decodeVector(
        packets: List<ByteArray>,
        channels: Int,
        outFile: File?,
    ): ShortArray {
        val csd = opusHead(channels)
        val samples = ShortArrayBuilder()
        val buffer = ByteBuffer.allocateDirect(MAX_PCM_BYTES).order(ByteOrder.nativeOrder())
        OpusNativeDecoder(channels, csd = csd).use { decoder ->
            packets.forEachIndexed { index, packet ->
                try {
                    decoder.decode(packet, packet.size)
                } catch (error: IllegalArgumentException) {
                    throw IllegalArgumentException("第 $index 包（${packet.size} 字节）：${error.message}", error)
                }
                val bytes = decoder.sampleCount * channels * Short.SIZE_BYTES
                if (bytes == 0) return@forEachIndexed
                buffer.clear()
                decoder.writePcm(buffer, PcmEncoding.INT16)
                val shorts = buffer.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
                shorts.limit(decoder.sampleCount * channels)
                while (shorts.hasRemaining()) samples.add(shorts.get())
            }
        }
        val result = samples.toArray()
        if (outFile != null) {
            outFile.parentFile?.mkdirs()
            outFile.outputStream().use { out ->
                val bytes = ByteArray(result.size * Short.SIZE_BYTES)
                for (index in result.indices) {
                    val value = result[index].toInt()
                    bytes[2 * index] = (value and 0xFF).toByte()
                    bytes[2 * index + 1] = ((value shr 8) and 0xFF).toByte()
                }
                out.write(bytes)
            }
            outFile.setReadable(true, false)
            outFile.parentFile?.setExecutable(true, false)
            outFile.parentFile?.setReadable(true, false)
        }
        return result
    }

    private fun compareWithReference(
        actual: ShortArray,
        reference: ShortArray,
        channels: Int,
    ): ErrorStats {
        val frames = reference.size / 2
        var signal = 0.0
        var noise = 0.0
        var maxError = 0
        for (frame in 0 until frames) {
            val left = reference[2 * frame].toDouble()
            val right = reference[2 * frame + 1].toDouble()
            for (channel in 0 until channels) {
                val expected = if (channels == 1) 0.5 * (left + right) else {
                    if (channel == 0) left else right
                }
                val value = actual[frame * channels + channel].toDouble()
                val diff = value - expected
                noise += diff * diff
                signal += expected * expected
                maxError = maxOf(maxError, abs(diff).toInt())
            }
        }
        val snr = if (noise <= 0.0) Double.POSITIVE_INFINITY else {
            10.0 * log10((signal.coerceAtLeast(1.0)) / noise)
        }
        return ErrorStats(snr, maxError)
    }

    private fun readReference(file: File): ShortArray {
        val bytes = file.readBytes()
        val result = ShortArray(bytes.size / Short.SIZE_BYTES)
        for (index in result.indices) {
            val lo = bytes[2 * index].toInt() and 0xFF
            val hi = bytes[2 * index + 1].toInt() shl 8
            result[index] = (lo or hi).toShort()
        }
        return result
    }

    private fun readBitPackets(file: File): List<ByteArray> {
        val packets = mutableListOf<ByteArray>()
        RandomAccessFile(file, "r").use { input ->
            val header = ByteArray(8)
            while (true) {
                val read = input.read(header)
                if (read < 8) break
                val length = ((header[0].toInt() and 0xFF) shl 24) or
                    ((header[1].toInt() and 0xFF) shl 16) or
                    ((header[2].toInt() and 0xFF) shl 8) or
                    (header[3].toInt() and 0xFF)
                val packet = ByteArray(length)
                input.readFully(packet)
                packets += packet
            }
        }
        return packets
    }

    private fun opusHead(channels: Int): ByteArray = ByteArray(19).also { bytes ->
        "OpusHead".forEachIndexed { index, char -> bytes[index] = char.code.toByte() }
        bytes[8] = 1
        bytes[9] = channels.toByte()
        bytes[12] = 0x80.toByte()
        bytes[13] = 0xBB.toByte()
    }

    private class ShortArrayBuilder {
        private var data = ShortArray(4096)
        private var size = 0

        fun add(value: Short) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = value
        }

        fun toArray(): ShortArray = data.copyOf(size)
    }

    private data class ErrorStats(val snrDb: Double, val maxAbsError: Int)

    private companion object {
        const val MAX_PCM_BYTES = 5760 * 2 * 4
        const val MAX_PACKET_BYTES = 1275
        const val MIN_SNR_DB = 40.0
        const val MAX_ABS_ERROR = 1024
        const val PADDING_BYTES = 8_600_000
    }
}