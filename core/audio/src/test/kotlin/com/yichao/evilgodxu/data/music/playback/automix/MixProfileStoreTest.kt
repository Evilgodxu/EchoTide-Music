package com.yichao.evilgodxu.data.music.playback.automix

import com.yichao.evilgodxu.data.music.model.MusicTrack
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 混音画像的二进制编解码往返与磁盘缓存的指纹失效 */
class MixProfileStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `画像编解码往返保留节拍调性人声锚点与逐帧特征`() {
        val head = features(startUs = 0L, durationUs = 48_000_000L, seed = 1)
        val tail = features(startUs = 195_000_000L, durationUs = 45_000_000L, seed = 2)
        val profile = TrackMixProfile(
            fingerprint = MixProfileFingerprint("file:///music/a.flac", 12345L, 678_901L),
            durationUs = 240_000_000L,
            head = head,
            tail = tail,
        )
        val decoded = MixProfileCodec.decode(MixProfileCodec.encode(profile))
        assertNotNull(decoded)
        decoded!!
        assertEquals(profile.fingerprint, decoded.fingerprint)
        assertEquals(profile.durationUs, decoded.durationUs)
        assertSegmentEquals(head, decoded.head!!)
        assertSegmentEquals(tail, decoded.tail!!)
    }

    @Test
    fun `画像编解码往返保留输出规格且规格不一致给出原因`() {
        val a = TrackMixProfile(
            fingerprint = MixProfileFingerprint("file:///music/a.flac", 0L, 0L),
            durationUs = 100_000_000L,
            head = null,
            tail = null,
            sampleRate = 48_000,
            channelCount = 2,
        )
        val decoded = MixProfileCodec.decode(MixProfileCodec.encode(a))!!
        assertEquals(48_000, decoded.sampleRate)
        assertEquals(2, decoded.channelCount)
        assertNull(mixOutputMismatch(decoded.sampleRate, decoded.channelCount, 48_000, 2))
        assertTrue(mixOutputMismatch(48_000, 2, 44_100, 2)!!.contains("48000Hz/2ch"))
        // 任一侧规格未知按相容处理，交给实际开轨校验
        assertNull(mixOutputMismatch(0, 0, 44_100, 2))
    }

    @Test
    fun `缺失的段落解码后仍为空且畸形字节返回空`() {
        val profile = TrackMixProfile(
            fingerprint = MixProfileFingerprint("file:///music/b.flac", 0L, 0L),
            durationUs = 100_000_000L,
            head = features(0L, 48_000_000L, 3),
            tail = null,
        )
        val decoded = MixProfileCodec.decode(MixProfileCodec.encode(profile))!!
        assertNotNull(decoded.head)
        assertNull(decoded.tail)

        val bytes = MixProfileCodec.encode(profile)
        assertNull(MixProfileCodec.decode(bytes.copyOf(bytes.size - 10)))
        assertNull(MixProfileCodec.decode(ByteArray(8)))
        val tampered = bytes.copyOf().also { it[3] = 0 }
        assertNull(MixProfileCodec.decode(tampered))
    }

    @Test
    fun `分段写入合并头尾且文件指纹变化后缓存失效`() {
        val store = MixProfileStore(temporaryFolder.newFolder("mix_profiles"))
        val audio = File(temporaryFolder.root, "song.flac").apply { writeBytes(ByteArray(1024)) }
        val track = track(id = 7L, path = audio.absolutePath, modifiedMs = 1_000L)

        assertNull(store.read(track))
        assertTrue(!store.isComplete(track))

        val head = features(0L, 48_000_000L, 4)
        store.saveFragment(track, 200_000_000L, head = head)
        val afterHead = store.read(track)
        assertNotNull(afterHead)
        assertEquals(200_000_000L, afterHead!!.durationUs)
        assertNotNull(afterHead.head)
        assertNull(afterHead.tail)
        assertTrue(!store.isComplete(track))

        val tail = features(155_000_000L, 45_000_000L, 5)
        store.saveFragment(track, 200_000_000L, tail = tail)
        val complete = store.read(track)!!
        assertNotNull(complete.head)
        assertNotNull(complete.tail)
        assertTrue(store.isComplete(track))

        // 文件被替换：同一来源的旧画像失去可信度并被清掉
        val replaced = track.copy(fileModifiedMs = 2_000L)
        assertNull(store.read(replaced))
        assertTrue(!store.isComplete(track))
    }

    @Test
    fun `损坏的画像文件读取返回空并删除`() {
        val dir = temporaryFolder.newFolder("mix_profiles_corrupt")
        val store = MixProfileStore(dir)
        val track = track(id = 9L, path = "", modifiedMs = 0L)
        store.saveFragment(track, 90_000_000L, head = features(0L, 48_000_000L, 6))
        dir.listFiles()!!.forEach { it.writeBytes(byteArrayOf(1, 2, 3)) }
        assertNull(store.read(track))
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    private fun track(id: Long, path: String, modifiedMs: Long): MusicTrack = MusicTrack(
        id = id,
        path = path,
        audioUri = "file:///music/song.flac",
        title = "song",
        artist = "artist",
        duration = 200_000L,
        albumId = 0L,
        fileModifiedMs = modifiedMs,
    )

    private fun assertSegmentEquals(expected: AutoMixSegmentFeatures, actual: AutoMixSegmentFeatures) {
        assertEquals(expected.startUs, actual.startUs)
        assertEquals(expected.segmentDurationUs, actual.segmentDurationUs)
        assertEquals(expected.leadingSilenceUs, actual.leadingSilenceUs)
        assertEquals(expected.trailingSilenceUs, actual.trailingSilenceUs)
        assertEquals(expected.tempoBpm, actual.tempoBpm, 1e-3f)
        assertEquals(expected.tempoConfidence, actual.tempoConfidence, 1e-5f)
        assertEquals(expected.beatPeriodUs, actual.beatPeriodUs)
        assertEquals(expected.beatOffsetUs, actual.beatOffsetUs)
        assertEquals(expected.barOffsetUs, actual.barOffsetUs)
        assertEquals(expected.key, actual.key)
        assertEquals(expected.chroma.toList(), actual.chroma.toList())
        assertEquals(expected.featureStepUs, actual.featureStepUs)
        assertEquals(expected.rmsDb.size, actual.rmsDb.size)
        assertEquals(expected.bassRatio.size, actual.bassRatio.size)
        assertEquals(expected.midRatio.size, actual.midRatio.size)
        for (i in expected.rmsDb.indices) {
            assertEquals(expected.rmsDb[i], actual.rmsDb[i], 0.26f)
            assertEquals(expected.bassRatio[i], actual.bassRatio[i], 1f / 255f + 1e-4f)
            assertEquals(expected.midRatio[i], actual.midRatio[i], 1f / 255f + 1e-4f)
        }
        assertEquals(expected.firstVocalOnsetUs, actual.firstVocalOnsetUs)
        assertEquals(expected.lastPhraseEndUs, actual.lastPhraseEndUs)
        assertEquals(expected.firstVocalCueConfidence, actual.firstVocalCueConfidence, 1e-5f)
    }

    private fun features(startUs: Long, durationUs: Long, seed: Int): AutoMixSegmentFeatures {
        val frames = (durationUs / 50_000L).toInt()
        return AutoMixSegmentFeatures(
            startUs = startUs,
            segmentDurationUs = durationUs,
            leadingSilenceUs = 80_000L,
            trailingSilenceUs = 1_200_000L,
            tempoBpm = 124.5f + seed,
            tempoConfidence = 0.82f,
            beatPeriodUs = 481_900L,
            beatOffsetUs = 120_000L,
            barOffsetUs = 480_000L,
            key = MusicalKey(pitchClass = seed % 12, minor = seed % 2 == 0, confidence = 0.71f),
            chroma = FloatArray(12) { (it + seed) / 12f },
            featureStepUs = AutoMixSegmentAnalyzer.FEATURE_STEP_US,
            rmsDb = FloatArray(frames) { -12f - (it % 30) * 1.3f - seed },
            bassRatio = FloatArray(frames) { ((it + seed) % 10) / 10f },
            midRatio = FloatArray(frames) { ((it + seed * 3) % 15) / 15f },
            firstVocalOnsetUs = if (seed % 2 == 1) startUs + 6_400_000L else -1L,
            lastPhraseEndUs = if (seed % 2 == 0) startUs + 38_500_000L else -1L,
            firstVocalCueConfidence = 0.66f,
        )
    }
}