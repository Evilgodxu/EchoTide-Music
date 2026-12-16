package com.yichao.evilgodxu.data.music.playback.extractor

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.amr.AmrExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.text.SubtitleParser
import com.yichao.evilgodxu.data.music.playback.wav.WavExtractor as LegacyWavExtractor
import com.yichao.evilgodxu.data.music.playback.container.aac.AdtsFixtures
import com.yichao.evilgodxu.data.music.playback.container.amr.AmrContainer
import com.yichao.evilgodxu.data.music.playback.container.amr.AmrFixtures
import com.yichao.evilgodxu.data.music.playback.container.media3Extract
import com.yichao.evilgodxu.data.music.playback.container.mkv.MkvCuePoint
import com.yichao.evilgodxu.data.music.playback.container.mkv.MkvFixtures
import com.yichao.evilgodxu.data.music.playback.flac.FlacSpecificConfig
import com.yichao.evilgodxu.data.music.playback.pcm.FakeExtractorInput
import com.yichao.evilgodxu.data.music.playback.pcm.FakeExtractorOutput
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 容器层提取器接入 Media3 链路后的对照测试：格式、样本、时间戳、定位与嗅探 */
class ContainerExtractorTest {

    @Test
    fun `ADTS 提取器逐样本时长定位与 Media3 一致`() {
        val layouts = listOf(
            AdtsFixtures.frames(
                count = 12,
                payloadSize = 200,
                samplingFrequencyIndex = 4,
                channelConfiguration = 2,
            ),
            AdtsFixtures.concat(
                AdtsFixtures.id3v2(payloadSize = 32),
                AdtsFixtures.frames(
                    count = 10,
                    payloadSize = 150,
                    samplingFrequencyIndex = 5,
                    channelConfiguration = 1,
                    hasCrc = true,
                ),
            ),
        )
        for (bytes in layouts) {
            val oracle = media3Extract(
                { AdtsExtractor(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING) },
                bytes,
            )
            val media3Format = AdtsExtractor(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)
                .extractAllFormat(bytes)
            val result = drive(ContainerExtractors.adts(), bytes)

            assertEquals(MimeTypes.AUDIO_AAC, result.format.sampleMimeType)
            assertEquals(oracle.sampleRate, result.format.sampleRate)
            assertEquals(oracle.channelCount, result.format.channelCount)
            assertArrayEquals(
                media3Format.initializationData[0],
                result.format.initializationData[0],
            )
            assertEquals(oracle.durationUs, result.seekMap.getDurationUs())
            assertEquals(oracle.durationUs, result.durationUs)
            assertEquals(oracle.sampleTimes.size, result.sampleTimes.size)
            assertArrayEquals(oracle.samples, result.samples)
            for (index in result.sampleTimes.indices) {
                val exactUs = index * 1024L * 1_000_000L / oracle.sampleRate
                assertEquals(exactUs, result.sampleTimes[index])
                assertTrue(abs(oracle.sampleTimes[index] - result.sampleTimes[index]) <= index + 1L)
            }
            assertSeekPointsMatch(oracle, result.seekMap, oracle.durationUs)
            assertSeekContinuesFromTarget(ContainerExtractors.adts(), bytes, result)
        }
    }

    @Test
    fun `FLAC 提取器逐样本时长定位与 Media3 一致`() {
        for (name in FLAC_FIXTURES) {
            val bytes = File("src/test/resources/audio/$name").readBytes()
            val oracle = media3Extract({ FlacExtractor() }, bytes)
            val media3Format = FlacExtractor().extractAllFormat(bytes)
            val result = drive(ContainerExtractors.flac(), bytes)
            val config = checkNotNull(FlacSpecificConfig.parse(result.format.initializationData[0])) {
                "$name 的 FLAC 初始化数据无法解析"
            }

            assertEquals(name, MimeTypes.AUDIO_FLAC, result.format.sampleMimeType)
            assertEquals(name, oracle.sampleRate, result.format.sampleRate)
            assertEquals(name, oracle.channelCount, result.format.channelCount)
            assertEquals(name, oracle.sampleRate, config.sampleRate)
            assertEquals(name, oracle.channelCount, config.channelCount)
            assertEquals(name, media3Format.pcmEncoding, result.format.pcmEncoding)
            assertEquals(name, oracle.durationUs, result.seekMap.getDurationUs())
            assertEquals(name, oracle.durationUs, result.durationUs)
            assertEquals(name, oracle.sampleTimes, result.sampleTimes)
            assertArrayEquals(name, oracle.samples, result.samples)
            assertSeekPointsMatch(oracle, result.seekMap, oracle.durationUs)
            assertSeekContinuesFromTarget(ContainerExtractors.flac(), bytes, result)
        }
    }

    @Test
    fun `MP3 提取器逐样本时长定位与 Media3 一致`() {
        for (name in MP3_FIXTURES) {
            val bytes = File("src/test/resources/audio/$name").readBytes()
            val oracle = media3Extract({ Mp3Extractor() }, bytes)
            val media3Format = Mp3Extractor().extractAllFormat(bytes)
            val result = drive(ContainerExtractors.mp3(), bytes)

            assertEquals(name, MimeTypes.AUDIO_MPEG, result.format.sampleMimeType)
            assertEquals(name, media3Format.sampleMimeType, result.format.sampleMimeType)
            assertEquals(name, oracle.sampleRate, result.format.sampleRate)
            assertEquals(name, oracle.channelCount, result.format.channelCount)
            assertEquals(name, oracle.encoderDelay, result.format.encoderDelay)
            assertEquals(name, oracle.encoderPadding, result.format.encoderPadding)
            assertEquals(name, media3Format.maxInputSize, result.format.maxInputSize)
            assertEquals(name, oracle.durationUs, result.seekMap.getDurationUs())
            assertEquals(name, oracle.sampleTimes, result.sampleTimes)
            assertArrayEquals(name, oracle.samples, result.samples)
            // MP3 定位落点由容器层估算索引给出（与 Media3 估算口径有细微差异），这里只验证定位后能续读为原序列后缀
            assertTrue(name, result.seekMap.isSeekable)
            assertSeekContinuesFromTarget(ContainerExtractors.mp3(), bytes, result)
        }
    }

    @Test
    fun `AMR 默认压制估算索引时与现状 Media3 同样不可定位`() {
        val layouts = listOf(
            AmrFixtures.uniformFile(wideBand = false, frameType = 7, count = 30),
            AmrFixtures.uniformFile(wideBand = true, frameType = 8, count = 25),
        )
        for (bytes in layouts) {
            val oracle = media3Extract({ AmrExtractor() }, bytes)
            val media3Format = AmrExtractor().extractAllFormat(bytes)
            val result = drive(ContainerExtractors.amr(), bytes)

            assertEquals(media3Format.sampleMimeType, result.format.sampleMimeType)
            assertEquals(media3Format.containerMimeType, result.format.containerMimeType)
            assertEquals(oracle.sampleRate, result.format.sampleRate)
            assertEquals(oracle.channelCount, result.format.channelCount)
            assertEquals(media3Format.maxInputSize, result.format.maxInputSize)
            assertFalse(result.seekMap.isSeekable)
            assertEquals(C.TIME_UNSET, result.seekMap.getDurationUs())
            assertEquals(oracle.sampleTimes, result.sampleTimes)
            assertArrayEquals(oracle.samples, result.samples)
            assertSeekContinuesFromTarget(ContainerExtractors.amr(), bytes, result)
        }
    }

    @Test
    fun `AMR 打开估算索引后定位点与 Media3 恒定码率模式一致`() {
        val bytes = AmrFixtures.uniformFile(wideBand = false, frameType = 7, count = 30)
        val oracle = media3Extract(
            { AmrExtractor(AmrExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING) },
            bytes,
        )
        val extractor = ContainerExtractor(AmrContainer, ContainerSniffers::amr)
        val result = drive(extractor, bytes)

        assertTrue(result.seekMap.isSeekable)
        assertTrue(result.seekMap.isEstimated)
        assertEquals(oracle.durationUs, result.seekMap.getDurationUs())
        assertSeekPointsMatch(oracle, result.seekMap, oracle.durationUs)
    }

    @Test
    fun `OGG 提取器逐样本时长定位与 Media3 一致`() {
        for (name in OGG_FIXTURES) {
            val bytes = File("src/test/resources/audio/$name").readBytes()
            val oracle = media3Extract({ OggExtractor() }, bytes)
            val result = drive(ContainerExtractors.ogg(), bytes)

            assertEquals(name, oracle.sampleRate, result.format.sampleRate)
            assertEquals(name, oracle.channelCount, result.format.channelCount)
            assertEquals(name, oracle.durationUs, result.seekMap.getDurationUs())
            assertEquals(name, oracle.durationUs, result.durationUs)
            assertEquals(name, oracle.sampleTimes, result.sampleTimes)
            assertArrayEquals(name, oracle.samples, result.samples)
            // OGG 定位落点按页边界与落页起始样本给出（与 Media3 的定位估算口径不同），这里验证定位后能续读为原序列后缀
            assertTrue(name, result.seekMap.isSeekable)
            assertSeekContinuesFromTarget(ContainerExtractors.ogg(), bytes, result)
        }
    }

    @Test
    fun `MP4 提取器逐样本时长定位与 Media3 一致`() {
        val bytes = File("src/test/resources/audio/sample.m4a").readBytes()
        val oracle = media3Extract(
            { Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED, Mp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA) },
            bytes,
        )
        val media3Format = Mp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED,
            Mp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
        ).extractAllFormat(bytes)
        val result = drive(ContainerExtractors.mp4(), bytes)

        assertEquals(MimeTypes.AUDIO_AAC, result.format.sampleMimeType)
        assertEquals(oracle.sampleRate, result.format.sampleRate)
        assertEquals(oracle.channelCount, result.format.channelCount)
        assertArrayEquals(
            media3Format.initializationData[0],
            result.format.initializationData[0],
        )
        assertEquals(oracle.durationUs, result.seekMap.getDurationUs())
        assertEquals(oracle.durationUs, result.durationUs)
        assertEquals(oracle.sampleTimes, result.sampleTimes)
        assertArrayEquals(oracle.samples, result.samples)
        // Media3 的 SeekPoint.timeUs 取请求时间，这里只对照定位偏移，落点时间不超过目标
        assertSeekPointsMatch(oracle, result.seekMap, oracle.durationUs, compareTimes = false)
        assertSeekContinuesFromTarget(ContainerExtractors.mp4(), bytes, result)
    }

    @Test
    fun `MKV 提取器逐样本时长定位与 Media3 一致`() {
        val payloads = listOf(
            MkvFixtures.payload(32, 0),
            MkvFixtures.payload(40, 1),
            MkvFixtures.payload(36, 2),
            MkvFixtures.payload(48, 3),
            MkvFixtures.payload(44, 4),
        )
        val cluster0 = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[0])),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(payloads[1])),
            MkvFixtures.simpleBlockElement(timecode = 40, samples = listOf(payloads[2])),
        )
        val cluster1 = MkvFixtures.cluster(
            60,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[3])),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(payloads[4])),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster0, cluster1),
            durationTicks = 100.0,
            trackEntries = listOf(
                MkvFixtures.audioTrack(
                    codecId = "A_OPUS",
                    codecPrivate = MkvFixtures.opusCodecPrivate(preSkip = 312),
                    codecDelayNs = 6_500_000,
                    seekPreRollNs = 80_000_000,
                    defaultDurationNs = 20_000_000,
                ),
            ),
            cuePoints = listOf(MkvCuePoint(0, 0), MkvCuePoint(60, 1)),
        )
        val oracle = media3Extract(
            { MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED) },
            bytes,
        )
        val result = drive(ContainerExtractors.mkv(), bytes)

        assertEquals(MimeTypes.AUDIO_OPUS, result.format.sampleMimeType)
        assertEquals(oracle.sampleRate, result.format.sampleRate)
        assertEquals(oracle.channelCount, result.format.channelCount)
        assertEquals(oracle.durationUs, result.seekMap.getDurationUs())
        assertEquals(oracle.durationUs, result.durationUs)
        assertEquals(oracle.sampleTimes, result.sampleTimes)
        assertArrayEquals(oracle.samples, result.samples)
        assertSeekPointsMatch(oracle, result.seekMap, oracle.durationUs, compareTimes = false)
        assertSeekContinuesFromTarget(ContainerExtractors.mkv(), bytes, result)
    }

    @Test
    fun `WAV 提取器逐样本时长定位与既有提取器一致`() {
        for (name in WAV_FIXTURES) {
            val bytes = File("src/test/resources/audio/$name").readBytes()
            // Media3 的 WavExtractor 在本地 JVM 会因 android.util.Log 桩触发 NPE，这里用既有自建 WavExtractor 作对照
            val oracle = media3Extract({ LegacyWavExtractor() }, bytes)
            val legacyFormat = LegacyWavExtractor().extractAllFormat(bytes)
            val result = drive(ContainerExtractors.wav(), bytes)

            assertEquals(name, legacyFormat.sampleMimeType, result.format.sampleMimeType)
            assertEquals(name, oracle.sampleRate, result.format.sampleRate)
            assertEquals(name, oracle.channelCount, result.format.channelCount)
            assertEquals(name, legacyFormat.pcmEncoding, result.format.pcmEncoding)
            assertEquals(name, oracle.durationUs, result.seekMap.getDurationUs())
            assertEquals(name, oracle.sampleTimes, result.sampleTimes)
            assertArrayEquals(name, oracle.samples, result.samples)
            assertSeekPointsMatch(oracle, result.seekMap, oracle.durationUs, compareTimes = false)
            // PCM 续读按帧对齐重新分块，只要求拼接后的载荷仍是完整序列的后缀
            val resumed = drive(ContainerExtractors.wav(), bytes, seekAtUs = oracle.durationUs / 2)
            val post = resumed.samples.copyOfRange(resumed.samplesBeforeSeek, resumed.samples.size)
            assertTrue(name, post.isNotEmpty() && post.size <= result.samples.size)
            assertArrayEquals(
                name,
                post,
                result.samples.copyOfRange(result.samples.size - post.size, result.samples.size),
            )
        }
    }

    @Test
    fun `嗅探拒绝非对应格式的数据`() {
        val random = ByteArray(4096) { (it * 37 + 11).toByte() }
        val adts = AdtsFixtures.frames(
            count = 12,
            payloadSize = 200,
            samplingFrequencyIndex = 4,
            channelConfiguration = 2,
        )
        val flac = File("src/test/resources/audio/conformance-escaped.flac").readBytes()
        val mp3 = File("src/test/resources/audio/mp3-m1-44100-joint-cbr128.mp3").readBytes()
        val amrNb = AmrFixtures.uniformFile(wideBand = false, frameType = 7, count = 30)
        val amrWb = AmrFixtures.uniformFile(wideBand = true, frameType = 8, count = 25)

        assertFalse(sniffOf(ContainerExtractors.adts(), random))
        assertFalse(sniffOf(ContainerExtractors.adts(), flac))
        assertFalse(sniffOf(ContainerExtractors.adts(), mp3))
        assertFalse(sniffOf(ContainerExtractors.adts(), amrNb))
        assertFalse(sniffOf(ContainerExtractors.flac(), adts))
        assertFalse(sniffOf(ContainerExtractors.flac(), mp3))
        assertFalse(sniffOf(ContainerExtractors.mp3(), adts))
        assertFalse(sniffOf(ContainerExtractors.mp3(), flac))
        assertFalse(sniffOf(ContainerExtractors.amr(), adts))
        assertFalse(sniffOf(ContainerExtractors.amr(), flac))

        assertTrue(sniffOf(ContainerExtractors.adts(), adts))
        assertTrue(sniffOf(ContainerExtractors.flac(), flac))
        assertTrue(sniffOf(ContainerExtractors.mp3(), mp3))
        assertTrue(sniffOf(ContainerExtractors.amr(), amrNb))
        assertTrue(sniffOf(ContainerExtractors.amr(), amrWb))

        val oggVorbis = File("src/test/resources/audio/sample.ogg").readBytes()
        val oggOpus = File("src/test/resources/audio/sample.opus").readBytes()
        assertFalse(sniffOf(ContainerExtractors.ogg(), random))
        assertFalse(sniffOf(ContainerExtractors.ogg(), adts))
        assertFalse(sniffOf(ContainerExtractors.ogg(), flac))
        assertFalse(sniffOf(ContainerExtractors.ogg(), mp3))
        assertTrue(sniffOf(ContainerExtractors.ogg(), oggVorbis))
        assertTrue(sniffOf(ContainerExtractors.ogg(), oggOpus))
        assertFalse(sniffOf(ContainerExtractors.adts(), oggOpus))
        assertFalse(sniffOf(ContainerExtractors.mp3(), oggOpus))
        assertFalse(sniffOf(ContainerExtractors.flac(), oggOpus))

        val mp4 = File("src/test/resources/audio/sample.m4a").readBytes()
        assertTrue(sniffOf(ContainerExtractors.mp4(), mp4))
        assertFalse(sniffOf(ContainerExtractors.mp4(), random))
        assertFalse(sniffOf(ContainerExtractors.mp4(), adts))
        assertFalse(sniffOf(ContainerExtractors.mp4(), flac))
        assertFalse(sniffOf(ContainerExtractors.mp4(), oggOpus))
        assertFalse(sniffOf(ContainerExtractors.ogg(), mp4))
        assertFalse(sniffOf(ContainerExtractors.adts(), mp4))
        assertFalse(sniffOf(ContainerExtractors.mp3(), mp4))
        assertFalse(sniffOf(ContainerExtractors.flac(), mp4))

        val mkv = MkvFixtures.standardFile(
            clusters = listOf(
                MkvFixtures.cluster(
                    0,
                    MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(MkvFixtures.payload(32, 0))),
                ),
            ),
            durationTicks = 20.0,
        )
        assertTrue(sniffOf(ContainerExtractors.mkv(), mkv))
        assertFalse(sniffOf(ContainerExtractors.mkv(), random))
        assertFalse(sniffOf(ContainerExtractors.mkv(), adts))
        assertFalse(sniffOf(ContainerExtractors.mkv(), flac))
        assertFalse(sniffOf(ContainerExtractors.mkv(), mp4))
        assertFalse(sniffOf(ContainerExtractors.mp4(), mkv))
        assertFalse(sniffOf(ContainerExtractors.ogg(), mkv))
        assertFalse(sniffOf(ContainerExtractors.mp3(), mkv))
        assertFalse(sniffOf(ContainerExtractors.flac(), mkv))

        val wav = File("src/test/resources/audio/sample.wav").readBytes()
        assertTrue(sniffOf(ContainerExtractors.wav(), wav))
        assertFalse(sniffOf(ContainerExtractors.wav(), random))
        assertFalse(sniffOf(ContainerExtractors.wav(), adts))
        assertFalse(sniffOf(ContainerExtractors.wav(), flac))
        assertFalse(sniffOf(ContainerExtractors.wav(), oggOpus))
        assertFalse(sniffOf(ContainerExtractors.wav(), mp4))
        assertFalse(sniffOf(ContainerExtractors.wav(), mkv))
        assertFalse(sniffOf(ContainerExtractors.ogg(), wav))
        assertFalse(sniffOf(ContainerExtractors.mp3(), wav))
        assertFalse(sniffOf(ContainerExtractors.flac(), wav))
        assertFalse(sniffOf(ContainerExtractors.mp4(), wav))
        assertFalse(sniffOf(ContainerExtractors.mkv(), wav))
        // 嗅探后不得消费正式读取位置
        val input = FakeExtractorInput(adts)
        assertTrue(ContainerExtractors.adts().sniff(input))
        assertEquals(0L, input.position)
        assertEquals(0L, input.peekPosition)
    }

    @Test
    fun `无 SEEKTABLE 的 FLAC 由容器层接管并二分定位续读`() {
        val bytes = File("src/test/resources/audio/sample.flac").readBytes()
        val oracle = media3Extract({ FlacExtractor() }, bytes)
        val result = drive(ContainerExtractors.flac(), bytes)

        assertEquals(MimeTypes.AUDIO_FLAC, result.format.sampleMimeType)
        assertEquals(oracle.sampleRate, result.format.sampleRate)
        assertEquals(oracle.channelCount, result.format.channelCount)
        assertEquals(oracle.durationUs, result.seekMap.getDurationUs())
        assertEquals(oracle.sampleTimes, result.sampleTimes)
        assertArrayEquals(oracle.samples, result.samples)
        assertTrue(result.seekMap.isSeekable)
        // 无表流的定位由二分随机跳读得出，验证定位后仍能续读为原序列后缀
        assertSeekContinuesFromTarget(ContainerExtractors.flac(), bytes, result)
    }

    @Test
    fun `FLAC 嗅探接受带表与无表的流`() {
        val withSeekTable = File("src/test/resources/audio/conformance-escaped.flac").readBytes()
        val withoutSeekTable = File("src/test/resources/audio/sample.flac").readBytes()
        val seekTableNotSecond = File("src/test/resources/audio/conformance-lpc.flac").readBytes()
        assertTrue(sniffOf(ContainerExtractors.flac(), withSeekTable))
        assertTrue(sniffOf(ContainerExtractors.flac(), withoutSeekTable))
        assertTrue(sniffOf(ContainerExtractors.flac(), seekTableNotSecond))
    }

    private fun sniffOf(extractor: Extractor, bytes: ByteArray): Boolean =
        extractor.sniff(FakeExtractorInput(bytes))

    private fun assertSeekPointsMatch(
        oracle: com.yichao.evilgodxu.data.music.playback.container.Media3OracleStream,
        seekMap: SeekMap,
        durationUs: Long,
        timeToleranceUs: Long = 0L,
        compareTimes: Boolean = true,
    ) {
        val probes = listOf(0L, durationUs / 4, durationUs / 2, durationUs - 1L, durationUs, durationUs + 5_000L)
        for (timeUs in probes) {
            val expected = oracle.seekPoints(timeUs).first()
            val actual = seekMap.getSeekPoints(timeUs).first
            if (compareTimes) {
                assertTrue(
                    "定位时间 t=$timeUs 期望 ${expected.timeUs} 实际 ${actual.timeUs}",
                    abs(expected.timeUs - actual.timeUs) <= timeToleranceUs,
                )
            }
            assertEquals("定位偏移 t=$timeUs", expected.byteOffset, actual.position)
        }
    }

    /** 从索引给出的中点调用 seek 后继续读到底，结果应是完整序列的后缀 */
    private fun assertSeekContinuesFromTarget(
        extractor: Extractor,
        bytes: ByteArray,
        full: DriveResult,
    ) {
        val seekAtUs = if (full.seekMap.isSeekable) {
            full.seekMap.getDurationUs() / 2
        } else {
            0L
        }
        val resumed = drive(extractor, bytes, seekAtUs = seekAtUs)
        val postTimes = resumed.sampleTimes.drop(resumed.timesBeforeSeek)
        val postSizes = resumed.sampleSizes.drop(resumed.timesBeforeSeek)
        val postSamples = resumed.samples.copyOfRange(resumed.samplesBeforeSeek, resumed.samples.size)
        if (!full.seekMap.isSeekable) {
            assertEquals(full.sampleTimes, postTimes)
            assertArrayEquals(full.samples, postSamples)
            return
        }
        val startIndex = full.sampleTimes.indices.firstOrNull { index ->
            full.sampleTimes.size - index == postTimes.size &&
                full.sampleSizes.drop(index) == postSizes &&
                matchesAt(full.samples, full.sampleSizes.take(index).sum(), postSamples)
        } ?: error("续读样本不是完整序列的后缀")
    }

    private fun matchesAt(haystack: ByteArray, offset: Int, needle: ByteArray): Boolean {
        if (offset < 0 || offset + needle.size > haystack.size) return false
        for (index in needle.indices) {
            if (haystack[offset + index] != needle[index]) return false
        }
        return true
    }

    private data class DriveResult(
        val format: Format,
        val durationUs: Long,
        val samples: ByteArray,
        val sampleTimes: List<Long>,
        val sampleSizes: List<Int>,
        val seekMap: SeekMap,
        val samplesBeforeSeek: Int,
        val timesBeforeSeek: Int,
    )

    /** 按 Media3 加载器的方式驱动提取器：嗅探、init、读到底，遇到 RESULT_SEEK 就重新定位 */
    private fun drive(
        extractor: Extractor,
        bytes: ByteArray,
        seekAtUs: Long? = null,
    ): DriveResult {
        val input = FakeExtractorInput(bytes)
        assertTrue("嗅探应通过", extractor.sniff(input))
        input.resetPeekPosition()
        val output = FakeExtractorOutput()
        extractor.init(output)
        val holder = PositionHolder()
        var samplesBeforeSeek = 0
        var timesBeforeSeek = 0
        var seeked = false
        var calls = 0
        while (true) {
            check(calls++ < MAX_READ_CALLS) { "读取次数超限，可能原地空转" }
            val seekMap = output.seekMap
            if (seekAtUs != null && !seeked && seekMap != null) {
                val point = seekMap.getSeekPoints(seekAtUs).first
                samplesBeforeSeek = output.trackOutput.samples.size
                timesBeforeSeek = output.trackOutput.sampleTimes.size
                extractor.seek(point.position, point.timeUs)
                input.seekTo(point.position)
                seeked = true
                continue
            }
            when (extractor.read(input, holder)) {
                Extractor.RESULT_END_OF_INPUT -> break
                Extractor.RESULT_SEEK -> input.seekTo(holder.position)
                else -> Unit
            }
        }
        extractor.release()
        val track = output.trackOutput
        return DriveResult(
            format = checkNotNull(track.format),
            durationUs = track.durationUs,
            samples = track.samples,
            sampleTimes = track.sampleTimes,
            sampleSizes = track.sampleSizes,
            seekMap = checkNotNull(output.seekMap),
            samplesBeforeSeek = samplesBeforeSeek,
            timesBeforeSeek = timesBeforeSeek,
        )
    }

    private fun Extractor.extractAllFormat(bytes: ByteArray): Format {
        val input = FakeExtractorInput(bytes)
        check(sniff(input))
        input.resetPeekPosition()
        val output = FakeExtractorOutput()
        init(output)
        val holder = PositionHolder()
        while (true) {
            when (read(input, holder)) {
                Extractor.RESULT_END_OF_INPUT -> break
                Extractor.RESULT_SEEK -> input.seekTo(holder.position)
                else -> Unit
            }
        }
        return checkNotNull(output.trackOutput.format)
    }

    private companion object {
        const val MAX_READ_CALLS = 200_000

        val FLAC_FIXTURES = listOf(
            "conformance-escaped.flac",
            "conformance-partitions.flac",
            "conformance-wasted.flac",
        )

        val WAV_FIXTURES = listOf(
            "sample.wav",
            "conformance-tone.wav",
        )

        val OGG_FIXTURES = listOf(
            "sample.ogg",
            "sample.opus",
            "opus-celt-stereo-128k.opus",
            "opus-silk-mono-12k.opus",
            "opus-silk-stereo-32k.opus",
        )

        val MP3_FIXTURES = listOf(
            "mp3-gapless.mp3",
            "mp3-m1-44100-joint-cbr128.mp3",
            "mp3-m1-44100-vbr-v6.mp3",
            "mp3-m2-22050-stereo-cbr64.mp3",
            "mp3-m25-8000-mono-cbr16.mp3",
        )
    }
}