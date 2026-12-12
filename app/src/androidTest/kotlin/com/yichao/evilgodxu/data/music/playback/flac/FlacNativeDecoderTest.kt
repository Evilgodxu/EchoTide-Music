package com.yichao.evilgodxu.data.music.playback.flac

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
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * FLAC 解码核的真机验收。
 *
 * 夹具由 tools/flac_fixture/generate.py 按位流规范手写生成，期望 PCM 与之一同写出；
 * 四种单声道子帧各占一个文件，另有左/侧立体声一个，便于定位问题。
 * 夹具是否合法，由平台的 FLAC 解码器反向验证：平台解出同样的样本，才说明这份夹具
 * 不是"自己写给自己看"。
 */
@RunWith(AndroidJUnit4::class)
class FlacNativeDecoderTest {

    @Test
    fun `逐个夹具与参考 PCM 一致`() {
        val failures = FIXTURES.mapNotNull { name ->
            val expected = readAsset(name.replace(".flac", ".pcm"))
            val actual = runCatching { decodeWithNative(readAsset(name)) }.getOrElse {
                return@mapNotNull "$name 解码抛异常：${it.message}"
            }
            if (expected.contentEquals(actual)) {
                null
            } else {
                "$name 期望 ${expected.size} 字节，实际 ${actual.size} 字节，${firstDifference(expected, actual)}"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `夹具被平台解码器认可`() {
        val failures = PLATFORM_FIXTURES.mapNotNull { name ->
            val expected = readAsset(name.replace(".flac", ".pcm"))
            val attempt = runCatching { decodeWithPlatform(name) }
            val actual = attempt.getOrNull()
            when {
                actual == null -> "$name 平台解码失败：${attempt.exceptionOrNull()?.message}"
                expected.contentEquals(actual) -> null
                else -> "$name 平台输出 ${actual.size} 字节，期望 ${expected.size} 字节，${firstDifference(expected, actual)}"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * 官方一致性测试集（ietf-wg-cellar/flac-test-files）自带解出 PCM 的 MD5，
     * 16 位立体声，正好是我们输出 INT16 的口径，不需要外部解码器即可判定对错。
     */
    @Test
    fun `官方一致性文件的 PCM 摘要与 STREAMINFO 一致`() {
        val failures = CONFORMANCE.mapNotNull { name ->
            val file = readAsset(name)
            val actual = runCatching { decodeWithNative(file) }.getOrElse {
                return@mapNotNull "$name 解码抛异常：${it.message}"
            }
            val expected = streamInfoDigest(file)
            if (expected == digest(actual)) {
                null
            } else {
                "$name 摘要不一致：期望 $expected，实际 ${digest(actual)}（${actual.size} 字节）"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * 32 位立体声走中/侧分配，侧声道是 33 位，只能放进 int64 缓冲。
     * 参考 PCM 由夹具生成器按 32 位小端写出一份，按原值比对（INT32 编码不做缩放）。
     */
    @Test
    fun `32 位立体声的中侧子帧与参考 PCM 一致`() {
        val file = readAsset("flac-stereo32-midside.flac")
        val expected = readAsset("flac-stereo32-midside.pcm")
        val actual = runCatching { decodeWithNative(file, PcmEncoding.INT32) }.getOrElse {
            throw AssertionError("32 位夹具解码抛异常：${it.message}", it)
        }
        assertTrue(
            "PCM 与参考不一致：期望 ${expected.size} 字节，实际 ${actual.size} 字节",
            expected.contentEquals(actual),
        )
    }

    @Test
    fun `STREAMINFO 解析出编码参数`() {
        val config = requireNotNull(FlacSpecificConfig.parse(readAsset("flac-fixed2-mono16.flac"))) {
            "STREAMINFO 应能解析"
        }

        assertEquals(44100, config.sampleRate)
        assertEquals(1, config.channelCount)
        assertEquals(16, config.bitsPerSample)
        assertEquals(2048, config.maxBlockSize)
        assertEquals(8192L, config.totalSamples)
    }

    /**
     * media3 适配层：按真实帧边界逐帧喂入，输出须与参考 PCM 逐字节一致。
     *
     * [SimpleDecoder] 自建解码线程，`dequeueOutputBuffer()` 只交出已完成的结果，
     * 取不到要等而不等于失败；拿队列里的空结果当"没解出来"是这里唯一的坑。
     */
    @Test
    fun `media3 适配层逐帧喂入与参考 PCM 一致`() {
        val file = readAsset("flac-lpc1-mono16.flac")
        val expected = readAsset("flac-lpc1-mono16.pcm")
        val config = requireNotNull(FlacSpecificConfig.parse(file)) { "STREAMINFO 应能解析" }
        val frames = frameRanges(file, config)
        val decoder = FlacDecoder(
            config = config,
            outputEncoding = PcmEncoding.INT16,
            numInputBuffers = 4,
            numOutputBuffers = 4,
            maxInputBufferSize = frames.maxOf { (_, size) -> size },
        )
        val pcm = ByteArrayOutputStream()
        try {
            frames.forEachIndexed { index, (offset, size) ->
                val input = requireNotNull(decoder.dequeueInputBuffer()) { "第 $index 帧没有可用的输入缓冲" }
                input.ensureSpaceForWrite(size)
                val data = requireNotNull(input.data) { "第 $index 帧的输入缓冲没有可写区域" }
                data.put(file, offset, size)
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
            }
        } finally {
            decoder.release()
        }

        val actual = pcm.toByteArray()
        assertTrue(
            "PCM 与参考不一致：期望 ${expected.size} 字节，实际 ${actual.size} 字节，" +
                firstDifference(expected, actual),
            expected.contentEquals(actual),
        )
    }

    /** 适配层是播放实际走的那条路：坏帧不得变成 DecoderException，而要交出一段静音 */
    @Test
    fun `media3 适配层遇到损坏帧补静音而不报错`() {
        val file = readAsset("conformance-wasted.flac")
        val config = requireNotNull(FlacSpecificConfig.parse(file)) { "STREAMINFO 应能解析" }
        val ranges = frameRanges(file, config)
        val decoder = FlacDecoder(
            config = config,
            outputEncoding = PcmEncoding.INT16,
            numInputBuffers = 4,
            numOutputBuffers = 4,
            maxInputBufferSize = ranges.maxOf { (_, size) -> size },
        )
        try {
            feed(decoder, file, ranges[0], timeUs = 0)
            val first = awaitOutput(decoder, 0)
            val firstBytes = first.readBytes()
            assertTrue("首帧应有 PCM 输出", firstBytes.isNotEmpty())

            val garbage = ByteArray(ranges[1].second) { 0x11 }
            feed(decoder, garbage, 0, garbage.size, timeUs = 20_000)
            val second = awaitOutput(decoder, 1)
            val secondBytes = second.readBytes()
            assertEquals("坏帧应补上一帧块长的静音", firstBytes.size, secondBytes.size)
            assertTrue("补出来的应是静音", secondBytes.all { it == 0.toByte() })
        } finally {
            decoder.release()
        }
    }

    private fun feed(
        decoder: FlacDecoder,
        data: ByteArray,
        range: Pair<Int, Int>,
        timeUs: Long,
    ) {
        feed(decoder, data, range.first, range.second, timeUs)
    }

    private fun feed(
        decoder: FlacDecoder,
        data: ByteArray,
        offset: Int,
        size: Int,
        timeUs: Long,
    ) {
        val input = requireNotNull(decoder.dequeueInputBuffer()) { "没有可用的输入缓冲" }
        input.ensureSpaceForWrite(size)
        requireNotNull(input.data).apply {
            put(data, offset, size)
            flip()
        }
        input.timeUs = timeUs
        decoder.queueInputBuffer(input)
    }

    private fun SimpleDecoderOutputBuffer.readBytes(): ByteArray = try {
        val view = requireNotNull(data) { "没有输出缓冲" }
        ByteArray(view.remaining()).also { view.get(it) }
    } finally {
        release()
    }

    /**
     * 坏帧容错：解码失败时先找下一个帧头，找不到就用上一帧块长补静音。
     * 播放侧靠这条继续出样本，而不是让 ExoPlayer 把整首停下来。
     */
    @Test
    fun `整段没有可解帧时补上一帧块长的静音`() {
        val file = readAsset("conformance-wasted.flac")
        val config = requireNotNull(FlacSpecificConfig.parse(file)) { "STREAMINFO 应能解析" }
        val ranges = frameRanges(file, config)
        FlacNativeDecoder(config).use { decoder ->
            decoder.decode(file, ranges[0].first, ranges[0].second)
            val blockSize = decoder.sampleCount
            // 不含同步码的一块垃圾：既解不出，也找不到下一个帧头
            val garbage = ByteArray(ranges[1].second) { 0x11 }
            decoder.decodeSkippingCorrupt(garbage, garbage.size)

            assertEquals("块长未知前应沿用上一帧", blockSize, decoder.sampleCount)
            assertEquals("整段都该跳过", garbage.size, decoder.skippedBytes)
            assertTrue("应留下失败原因", decoder.lastFailure != null)
            val bytes = framePcm(decoder)
            assertEquals(blockSize * config.channelCount * Short.SIZE_BYTES, bytes.size)
            assertTrue("补出来的应是静音", bytes.all { it == 0.toByte() })
        }
    }

    @Test
    fun `损坏帧后续解对齐到下一个有效帧`() {
        val file = readAsset("conformance-wasted.flac")
        val config = requireNotNull(FlacSpecificConfig.parse(file)) { "STREAMINFO 应能解析" }
        val ranges = frameRanges(file, config)
        val target = ranges.size / 2
        val corrupted = file.copyOf()
        // 保留帧头，破坏子帧数据：帧头坏掉的话容器层会把这段并进上一帧
        for (index in 0 until 16) {
            val at = ranges[target].first + 12 + index
            corrupted[at] = (corrupted[at].toInt() xor 0x5A).toByte()
        }
        val nextOffset = ranges[target + 1].first
        val window = corrupted.copyOfRange(
            ranges[target].first,
            nextOffset + ranges[target + 1].second,
        )

        val expectedNext = FlacNativeDecoder(config).use { decoder ->
            decoder.decode(corrupted, nextOffset, ranges[target + 1].second)
            framePcm(decoder)
        }

        FlacNativeDecoder(config).use { decoder ->
            decoder.decodeSkippingCorrupt(window, window.size)
            assertEquals("应跳过整帧坏数据", ranges[target].second, decoder.skippedBytes)
            assertEquals("应解出下一帧", ranges[target + 1].second, decoder.consumedBytes)
            assertArrayEquals("续解的应是下一帧 PCM", expectedNext, framePcm(decoder))
        }
    }

    /** 把刚解出的一帧写成 INT16 PCM 字节 */
    private fun framePcm(decoder: FlacNativeDecoder): ByteArray {
        val byteCount = decoder.frameByteCount(PcmEncoding.INT16)
        val out = ByteBuffer.allocateDirect(byteCount)
        val written = decoder.writePcm(out, PcmEncoding.INT16)
        assertEquals(byteCount, written)
        return ByteArray(written).also { bytes ->
            out.duplicate().apply {
                position(0)
                limit(written)
            }.get(bytes)
        }
    }

    /** 用内核逐帧前进取每帧的偏移与字节数：适配层按真实帧长喂入才与播放一致 */
    private fun frameRanges(file: ByteArray, config: FlacSpecificConfig): List<Pair<Int, Int>> {
        val ranges = mutableListOf<Pair<Int, Int>>()
        FlacNativeDecoder(config).use { decoder ->
            var offset = audioOffset(file)
            while (offset < file.size) {
                decoder.decode(file, offset, file.size - offset)
                ranges += offset to decoder.consumedBytes
                offset += decoder.consumedBytes
            }
        }
        return ranges
    }

    /** 解码跑在解码器自己的线程上，取不到输出就等，超时才算失败 */
    private fun awaitOutput(decoder: FlacDecoder, frameIndex: Int): SimpleDecoderOutputBuffer {
        val deadline = SystemClock.elapsedRealtime() + OUTPUT_TIMEOUT_MS
        while (true) {
            decoder.dequeueOutputBuffer()?.let { return it }
            if (SystemClock.elapsedRealtime() >= deadline) {
                throw AssertionError("第 $frameIndex 帧在 $OUTPUT_TIMEOUT_MS ms 内没有解出输出")
            }
            Thread.sleep(OUTPUT_POLL_INTERVAL_MS)
        }
    }

    private fun decodeWithNative(file: ByteArray,
                                 encoding: PcmEncoding = PcmEncoding.INT16): ByteArray {
        val config = requireNotNull(FlacSpecificConfig.parse(file)) { "STREAMINFO 应能解析" }
        val pcm = ByteArrayOutputStream()
        FlacNativeDecoder(config).use { decoder ->
            val out = ByteBuffer.allocateDirect(
                config.maxBlockSize * config.channelCount * encoding.bytesPerSample,
            )
            var offset = audioOffset(file)
            while (offset < file.size) {
                try {
                    decoder.decode(file, offset, file.size - offset)
                } catch (e: RuntimeException) {
                    throw IllegalStateException("帧偏移 $offset：${e.message}", e)
                }
                val written = decoder.writePcm(out, encoding)
                val bytes = ByteArray(written)
                val view = out.duplicate()
                view.position(0)
                view.get(bytes, 0, written)
                pcm.write(bytes)
                offset += decoder.consumedBytes
            }
        }
        return pcm.toByteArray()
    }

    /** 用平台的 FLAC 解码器解同一份文件，只作夹具合法性的第三方裁判 */
    private fun decodeWithPlatform(name: String): ByteArray {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, name).also { it.writeBytes(readAsset(name)) }
        val extractor = MediaExtractor()
        extractor.setDataSource(file.path)
        val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
            extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) ==
                MediaFormat.MIMETYPE_AUDIO_FLAC
        } ?: error("$name 没有 FLAC 轨道")
        extractor.selectTrack(trackIndex)
        val format = extractor.getTrackFormat(trackIndex)

        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_FLAC)
        codec.configure(format, null, null, 0)
        codec.start()

        val pcm = ByteArrayOutputStream()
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
                    val bytes = ByteArray(info.size)
                    buffer.get(bytes)
                    pcm.write(bytes)
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
            }
        }
        codec.stop()
        codec.release()
        extractor.release()
        file.delete()
        return pcm.toByteArray()
    }

    /** 跳过 fLaC 标记与全部元数据块，返回首个音频帧的偏移 */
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

    private fun firstDifference(expected: ByteArray, actual: ByteArray): String {
        val limit = minOf(expected.size, actual.size)
        for (index in 0 until limit) {
            if (expected[index] != actual[index]) {
                return "下标 $index：期望 ${expected[index]}，实际 ${actual[index]}"
            }
        }
        return if (expected.size == actual.size) "无差异" else "长度不同"
    }

    /** STREAMINFO 里记录的 PCM 摘要：fLaC(4) + 块头(4) + 字段(18) 起 16 字节 */
    private fun streamInfoDigest(file: ByteArray): String =
        file.copyOfRange(26, 42).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun readAsset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open("audio/$name")
            .use { it.readBytes() }

    private companion object {
        /** 常量夹具只有几十字节，平台的容器嗅探认不出轨道，只由本核验证 */
        val PLATFORM_FIXTURES = listOf(
            "flac-verbatim-mono16.flac",
            "flac-fixed2-mono16.flac",
            "flac-lpc1-mono16.flac",
            "flac-stereo16-leftside.flac",
            "flac-fixed1-impulse-mono16.flac",
        )

        val CONFORMANCE = listOf(
            "conformance-partitions.flac",
            "conformance-lpc.flac",
            "conformance-escaped.flac",
            "conformance-wasted.flac",
        )

        val FIXTURES = listOf(
            "flac-constant-mono16.flac",
            "flac-verbatim-mono16.flac",
            "flac-fixed2-mono16.flac",
            "flac-lpc1-mono16.flac",
            "flac-stereo16-leftside.flac",
            "flac-fixed1-impulse-mono16.flac",
        )
        const val TIMEOUT_US = 10_000L

        /** 一帧的解码耗时为毫秒级，超时留足余量只为区分"还没轮到"与"永远不来" */
        const val OUTPUT_TIMEOUT_MS = 5_000L
        const val OUTPUT_POLL_INTERVAL_MS = 1L
    }
}
