package com.yichao.evilgodxu.data.music.playback.container.wav

import androidx.media3.common.C
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.Media3OracleStream
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import com.yichao.evilgodxu.data.music.playback.container.WavFixtures
import com.yichao.evilgodxu.data.music.playback.container.media3Extract
import com.yichao.evilgodxu.data.music.playback.wav.WavExtractor as LegacyWavExtractor
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WavConformanceTest {

    @Test
    fun `真实样本与既有提取器结果逐字节一致`() {
        assertConforms(File(FIXTURE).readBytes(), capacity = 64 * 1024)
    }

    @Test
    fun `双声道长载荷与既有提取器逐字节一致且定位点吻合`() {
        val payload = ByteArray(131_072) { (it % 251).toByte() }
        val wav = WavFixtures.riff(
            "fmt " to WavFixtures.fmtChunk(1, 2, 44_100, 16),
            "data" to payload,
        )
        assertConforms(wav, capacity = 16_000)
    }

    @Test
    fun `既有 WavExtractor 的分块时间戳与定位结果保持兼容`() {
        val payload = ByteArray(160_000) { (it % 251).toByte() }
        val wav = WavFixtures.riff(
            "fmt " to WavFixtures.fmtChunk(1, 1, 44_100, 16),
            "data" to payload,
        )
        val legacy = media3Extract({ LegacyWavExtractor() }, wav)
        val demuxer = checkNotNull(WavContainer.open(MemorySource(wav)))
        val packet = PacketBuffer(ByteBuffer.allocateDirect(64 * 1024))
        val times = mutableListOf<Long>()
        val out = ByteArrayOutputStream()
        while (demuxer.read(packet) == DemuxRead.Packet) {
            times += packet.timeUs
            val bytes = ByteArray(packet.payload.remaining())
            packet.payload.get(bytes)
            out.write(bytes)
        }

        assertEquals(legacy.sampleTimes, times)
        assertArrayEquals(legacy.samples, out.toByteArray())
        assertSeekConformsToLegacy(demuxer.seekIndex, legacy, demuxer.info.durationUs!!)
    }

    @Test
    fun `PCM8 与 PCM32 载荷直通交付`() {
        val payload8 = ByteArray(400) { it.toByte() }
        val wav8 = WavFixtures.riff(
            "fmt " to WavFixtures.fmtChunk(1, 1, 8_000, 8),
            "data" to payload8,
        )
        val demuxer8 = checkNotNull(WavContainer.open(MemorySource(wav8)))
        val format8 = demuxer8.info.format as PcmStreamFormat
        assertEquals(PcmSampleFormat.Unsigned8, format8.sampleFormat)
        assertEquals(400L, demuxer8.info.dataLengthBytes)
        assertEquals(50_000L, demuxer8.info.durationUs)

        val payload32 = ByteArray(16) { it.toByte() }
        val wav32 = WavFixtures.riff(
            "fmt " to WavFixtures.fmtChunk(1, 2, 48_000, 32),
            "data" to payload32,
        )
        val demuxer32 = checkNotNull(WavContainer.open(MemorySource(wav32)))
        val format32 = demuxer32.info.format as PcmStreamFormat
        assertEquals(PcmSampleFormat.Signed32, format32.sampleFormat)
        assertEquals(8, format32.frameSize)
        // 两帧 @48kHz ≈ 41.6μs
        assertEquals(41L, demuxer32.info.durationUs)
    }

    private fun assertConforms(bytes: ByteArray, capacity: Int) {
        val oracle = media3Extract({ LegacyWavExtractor() }, bytes)
        val demuxer = checkNotNull(WavContainer.open(MemorySource(bytes)))
        val pcm = demuxer.info.format as PcmStreamFormat

        assertEquals(oracle.pcmEncoding, pcmEncodingOf(pcm.sampleFormat))
        assertEquals(oracle.sampleRate, pcm.sampleRate)
        assertEquals(oracle.channelCount, pcm.channelCount)
        assertEquals(oracle.durationUs, demuxer.info.durationUs)
        assertEquals(oracle.samples.size.toLong(), demuxer.info.dataLengthBytes)

        val packet = PacketBuffer(ByteBuffer.allocateDirect(capacity))
        val collected = ByteArrayOutputStream()
        while (true) {
            if (demuxer.read(packet) == DemuxRead.EndOfStream) break
            val chunk = ByteArray(packet.payload.remaining())
            packet.payload.get(chunk)
            collected.write(chunk)
        }
        assertArrayEquals(oracle.samples, collected.toByteArray())

        val frameSize = pcm.frameSize
        val frameCount = (demuxer.info.dataLengthBytes / frameSize).toInt()
        val probeFrames = listOf(0, 1, frameCount / 3, frameCount / 2, frameCount - 1)
            .distinct()
            .filter { it in 0 until frameCount }
        for (frame in probeFrames) {
            val timeUs = AudioTime.samplesToDurationUs(frame.toLong(), pcm.sampleRate)
            val target = demuxer.seekIndex.resolve(timeUs)
            assertTargetInOracle(oracle, target, timeUs)
        }
        if (frameCount > 2) {
            val between = AudioTime.samplesToDurationUs(1, pcm.sampleRate) / 2
            if (between > 0) {
                val target = demuxer.seekIndex.resolve(between)
                assertTargetInOracle(oracle, target, between)
            }
        }
    }

    private fun assertTargetInOracle(oracle: Media3OracleStream, target: SeekTarget, timeUs: Long) {
        val points = oracle.seekPoints(timeUs)
        assertTrue(
            "定位点 $target 不在 Media3 的合法点 $points 中",
            points.any { it.timeUs == target.timeUs && it.byteOffset == target.byteOffset },
        )
    }

    private fun assertSeekConformsToLegacy(
        index: com.yichao.evilgodxu.data.music.playback.container.SeekIndex,
        legacy: Media3OracleStream,
        durationUs: Long,
    ) {
        val probes = listOf(0L, 1L, 12_345L, 500_000L, durationUs - 1, durationUs, durationUs + 1_000)
        for (timeUs in probes) {
            val target = index.resolve(timeUs)
            val point = legacy.seekPoints(timeUs).single()
            assertEquals("落点时间不符：t=$timeUs", point.timeUs, target.timeUs)
            assertEquals("落点偏移不符：t=$timeUs", point.byteOffset, target.byteOffset)
        }
    }

    private fun pcmEncodingOf(format: PcmSampleFormat): Int = when (format) {
        PcmSampleFormat.Unsigned8 -> C.ENCODING_PCM_8BIT
        PcmSampleFormat.Signed16 -> C.ENCODING_PCM_16BIT
        PcmSampleFormat.Signed24 -> C.ENCODING_PCM_24BIT
        PcmSampleFormat.Signed32 -> C.ENCODING_PCM_32BIT
        PcmSampleFormat.Float32 -> C.ENCODING_PCM_FLOAT
        PcmSampleFormat.Float64 -> C.ENCODING_PCM_DOUBLE
    }

    private companion object {
        const val FIXTURE = "src/test/resources/audio/sample.wav"
    }
}
