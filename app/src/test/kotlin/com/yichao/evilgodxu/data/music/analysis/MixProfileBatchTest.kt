package com.yichao.evilgodxu.data.music.analysis

import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.automix.MixProfileStore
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
import com.yichao.evilgodxu.data.music.playback.core.TrackOpener
import java.nio.ByteBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 曲库混音画像批量预分析：逐首写入完整画像、跳过已分析曲目、失败计数与控制器状态流 */
class MixProfileBatchTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `批量分析写入完整画像并让已分析曲目从待分析列表消失`() = runBlocking {
        val store = MixProfileStore(temporaryFolder.newFolder("mix_profiles"))
        val track = track(1L)
        val targets = MixProfileBatch.targets(listOf(track, track))
        assertEquals(1, targets.size)
        assertEquals(1, MixProfileBatch.uncomputed(store, targets).size)

        val summary = MixProfileBatch.run(fakeOpener(failIds = emptySet()), store, targets) {}
        assertEquals(1, summary.total)
        assertEquals(0, summary.failed)
        val profile = store.read(track)
        assertNotNull(profile)
        assertNotNull(profile!!.head)
        assertNotNull(profile.tail)
        assertTrue(store.isComplete(track))
        assertTrue(MixProfileBatch.uncomputed(store, targets).isEmpty())
    }

    @Test
    fun `解码失败的曲目只计入失败数且不中断整批`() = runBlocking {
        val store = MixProfileStore(temporaryFolder.newFolder("mix_profiles_fail"))
        val good = track(1L)
        val bad = track(2L)
        val summary = MixProfileBatch.run(fakeOpener(failIds = setOf(bad.id)), store, listOf(good, bad)) {}
        assertEquals(2, summary.total)
        assertEquals(1, summary.failed)
        assertEquals(1, summary.succeeded)
        assertTrue(store.isComplete(good))
        assertTrue(!store.isComplete(bad))
    }

    @Test
    fun `无本地路径的曲目不进入批量目标`() {
        val local = track(1L)
        val online = track(2L).copy(path = "", isOnlinePlay = true)
        assertEquals(listOf(local.id), MixProfileBatch.targets(listOf(local, online)).map { it.id })
    }

    @Test
    fun `控制器确认后开跑并在完成后给出成功失败计数`() = runBlocking {
        val store = MixProfileStore(temporaryFolder.newFolder("mix_profiles_ctrl"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val controller = MixProfileBatchController(
                scope = scope,
                opener = fakeOpener(failIds = emptySet()),
                store = store,
                libraryTracks = { listOf(track(1L), track(2L)) },
            )
            controller.open()
            assertEquals(BatchTaskStage.CONFIRM, controller.state.value.stage)
            assertEquals(2, controller.state.value.total)
            controller.toggleSkipComputed()
            assertTrue(!controller.state.value.skipComputed)
            controller.toggleSkipComputed()

            controller.start()
            val finished = withTimeout(30_000) {
                controller.state.first { it.stage == BatchTaskStage.FINISHED }
            }
            assertEquals(2, finished.total)
            assertEquals(2, finished.done)
            assertEquals(0, finished.failed)

            controller.dismiss()
            assertTrue(!controller.state.value.visible)
        } finally {
            scope.cancel()
        }
    }

    private fun track(id: Long): MusicTrack = MusicTrack(
        id = id,
        path = "/music/$id.flac",
        audioUri = "file:///music/$id.flac",
        title = "曲目$id",
        artist = "歌手",
        duration = 20_000L,
        albumId = 0L,
    )

    private fun fakeOpener(failIds: Set<Long>): TrackOpener = TrackOpener { entry ->
        if (entry.mediaId.toLongOrNull() in failIds) error("decode failed")
        openedTrack()
    }

    private fun openedTrack(): OpenedTrack {
        val sr = 8_000
        val ch = 2
        val info = AudioStreamInfo(
            format = PcmStreamFormat(PcmSampleFormat.Signed16, sr, ch),
            dataStartOffset = 0L,
            dataLengthBytes = 0L,
            durationUs = 20_000_000L,
        )
        return OpenedTrack(
            demuxer = SegmentDemuxer(info, 20, 100_000L),
            decoder = SineDecoder(ch, sr),
            outputEncoding = PcmEncoding.INT16,
            packetCapacity = 16,
        )
    }

    private class SegmentDemuxer(
        override val info: AudioStreamInfo,
        private val count: Int,
        private val durationUs: Long,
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