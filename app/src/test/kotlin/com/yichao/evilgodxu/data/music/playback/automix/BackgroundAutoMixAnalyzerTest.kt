package com.yichao.evilgodxu.data.music.playback.automix

import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import com.yichao.evilgodxu.data.music.playback.container.UnseekableIndex
import com.yichao.evilgodxu.data.music.playback.core.OpenedTrack
import com.yichao.evilgodxu.data.music.playback.core.TimelineEntry
import com.yichao.evilgodxu.data.music.playback.core.TrackOpener
import java.nio.ByteBuffer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 后台预分析器：非阻塞发起、跨调度器解码分析、关闭清理、画像缓存命中与写回 */
@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundAutoMixAnalyzerTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `预分析在请求线程只登记意图并在 IO 调度器完成画像与增益预取`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val opener = TrackOpener { entry ->
            if (entry.mediaId != "a" && entry.mediaId != "b") error("unexpected entry")
            openedTrack()
        }
        val analyzer = BackgroundAutoMixAnalyzer(
            opener = opener,
            previewGain = { entry -> if (entry.mediaId == "b") 0.75f else 1f },
            ioDispatcher = dispatcher,
        )
        val a = TimelineEntry("a", "file:///a.flac")
        val b = TimelineEntry("b", "file:///b.flac")

        analyzer.request(a, b, 30_000_000L, true)
        assertNull(analyzer.peek(a, b))

        advanceUntilIdle()
        val result = analyzer.peek(a, b)
        assertEquals(0.75f, result?.incomingGain ?: 0f, 0.0001f)
        assertEquals(30_000_000L, result?.incomingDurationUs ?: 0L)
        analyzer.close()
        assertNull(analyzer.peek(a, b))
    }

    @Test
    fun `首次分析写回画像缓存后再次请求不再解码`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = MixProfileStore(temporaryFolder.newFolder("mix_profiles"))
        val trackA = MusicTrack(1L, "", "file:///a.flac", "a", "", 30_000L, 0L)
        val trackB = MusicTrack(2L, "", "file:///b.flac", "b", "", 30_000L, 0L)
        var opens = 0
        val opener = TrackOpener { entry ->
            opens++
            if (entry.mediaId != "a" && entry.mediaId != "b") error("unexpected entry")
            openedTrack()
        }
        val a = TimelineEntry("a", "file:///a.flac")
        val b = TimelineEntry("b", "file:///b.flac")

        val first = BackgroundAutoMixAnalyzer(
            opener = opener,
            previewGain = { 1f },
            ioDispatcher = dispatcher,
            profileStore = store,
            trackOf = { entry -> if (entry.mediaId == "a") trackA else trackB },
        )
        first.request(a, b, 30_000_000L, true)
        advanceUntilIdle()
        assertNotNull(first.peek(a, b))
        val opensAfterFirst = opens
        assertTrue(opensAfterFirst > 0)
        assertNotNull(store.read(trackA)?.tail)
        assertNotNull(store.read(trackB)?.head)
        first.close()

        // 全新的分析器实例与空内存缓存：只能靠磁盘画像命中，不再打开任何曲目
        val second = BackgroundAutoMixAnalyzer(
            opener = opener,
            previewGain = { 1f },
            ioDispatcher = dispatcher,
            profileStore = store,
            trackOf = { entry -> if (entry.mediaId == "a") trackA else trackB },
        )
        second.request(a, b, 30_000_000L, true)
        advanceUntilIdle()
        val cached = second.peek(a, b)
        assertNotNull(cached)
        assertEquals(opensAfterFirst, opens)
        assertEquals(30_000_000L, cached!!.incomingDurationUs)
        assertTrue(cached.overlapSupported)
        assertEquals(8_000, store.read(trackA)?.sampleRate)
        assertEquals(2, store.read(trackA)?.channelCount)
        assertEquals(8_000, store.read(trackB)?.sampleRate)
        assertEquals(2, store.read(trackB)?.channelCount)
        second.close()
    }

    @Test
    fun `输出规格不一致的相邻对子标记不可重叠并写明原因`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val opener = TrackOpener { entry ->
            when (entry.mediaId) {
                "a" -> openedTrack(sampleRate = 8_000)
                "b" -> openedTrack(sampleRate = 16_000)
                else -> error("unexpected entry")
            }
        }
        val analyzer = BackgroundAutoMixAnalyzer(
            opener = opener,
            previewGain = { 1f },
            ioDispatcher = dispatcher,
        )
        val a = TimelineEntry("a", "file:///a.flac")
        val b = TimelineEntry("b", "file:///b.flac")

        analyzer.request(a, b, 30_000_000L, true)
        advanceUntilIdle()
        val result = analyzer.peek(a, b)
        assertNotNull(result)
        assertEquals(false, result!!.overlapSupported)
        assertTrue(result.overlapUnsupportedReason.contains("8000Hz/2ch"))
        assertTrue(result.overlapUnsupportedReason.contains("16000Hz/2ch"))
        analyzer.close()
    }

    private fun openedTrack(sampleRate: Int = 8_000): OpenedTrack {
        val sr = sampleRate
        val ch = 2
        val info = AudioStreamInfo(
            format = PcmStreamFormat(PcmSampleFormat.Signed16, sr, ch),
            dataStartOffset = 0L,
            dataLengthBytes = 0L,
            durationUs = 30_000_000L,
        )
        return OpenedTrack(
            demuxer = SegmentDemuxer(info, 20, 100_000L, sr, ch),
            decoder = SineDecoder(ch, sr),
            outputEncoding = PcmEncoding.INT16,
            packetCapacity = 16,
        )
    }

    private class SegmentDemuxer(
        override val info: AudioStreamInfo,
        private val count: Int,
        private val durationUs: Long,
        private val sr: Int,
        private val ch: Int,
    ) : AudioDemuxer {
        override val seekIndex: SeekIndex = UnseekableIndex(0L)
        private var index = 0

        override fun seek(timeUs: Long): SeekTarget {
            index = (timeUs.coerceAtLeast(0L) / durationUs).toInt().coerceIn(0, count)
            return SeekTarget(0L, timeUs, true)
        }

        override fun read(packet: PacketBuffer): DemuxRead {
            if (index >= count) return DemuxRead.EndOfStream
            packet.timeUs = index * durationUs
            packet.durationUs = durationUs
            index++
            packet.payload.clear()
            packet.payload.put(1)
            packet.payload.flip()
            return DemuxRead.Packet
        }

        override fun close() = Unit
    }

    private class SineDecoder(
        override val channelCount: Int,
        override val sampleRate: Int,
    ) : InProcessDecoder {
        private var phase = 0

        override val sampleCount: Int get() = 800 * channelCount

        override fun decode(data: ByteArray, length: Int) = Unit

        override fun frameByteCount(encoding: PcmEncoding): Int =
            800 * channelCount * encoding.bytesPerSample

        override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
            for (i in 0 until 800) {
                phase = (phase + 1) % 40
                val value = if (phase < 20) 6000 else -6000
                repeat(channelCount) {
                    when (encoding) {
                        PcmEncoding.INT16 -> out.putShort(value.toShort())
                        PcmEncoding.FLOAT -> out.putFloat(value / 32768f)
                        else -> out.putShort(value.toShort())
                    }
                }
            }
            return 800 * channelCount * encoding.bytesPerSample
        }

        override fun close() = Unit
    }
}
