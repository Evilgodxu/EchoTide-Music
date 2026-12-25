package com.yichao.evilgodxu.data.music.playback.audio
import com.yichao.evilgodxu.data.music.metadata.TagField
import com.yichao.evilgodxu.data.music.metadata.TrackTagFields
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.core.TimelineEntry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** ReplayGain 参数加载适配：开关、来源与标签折算 */
class ReplayGainParameterLoaderTest {

    private fun track(id: Long, local: Boolean) = MusicTrack(
        id = id,
        path = if (local) "/music/$id.flac" else "",
        audioUri = if (local) "file:///music/$id.flac" else "https://example.com/$id.mp3",
        title = "曲目 $id",
        artist = "歌手",
        duration = 180_000L,
        albumId = 1L,
    )

    private fun entry(id: Long) = TimelineEntry(mediaId = id.toString(), sourceKey = "source-$id")

    private fun fields(gain: String?, peak: String? = null) = TrackTagFields.build {
        put(TagField.REPLAY_GAIN_TRACK_GAIN, gain)
        put(TagField.REPLAY_GAIN_TRACK_PEAK, peak)
    }

    @Test
    fun `关闭增益时统一返回原样且不读标签`() = runTest {
        var reads = 0
        val loader = ReplayGainParameterLoader(
            trackOf = { track(1, local = true) },
            gainEnabled = { false },
            readFields = {
                reads++
                fields("-6.00 dB")
            },
        )
        assertEquals(1f, loader.load(entry(1)).linearGain, 0f)
        assertEquals(0, reads)
    }

    @Test
    fun `未知曲目与在线曲目返回原样且不读标签`() = runTest {
        var reads = 0
        val tracks = mapOf("1" to track(1, local = false))
        val loader = ReplayGainParameterLoader(
            trackOf = { tracks[it] },
            gainEnabled = { true },
            readFields = {
                reads++
                fields("-6.00 dB")
            },
        )
        assertEquals(1f, loader.load(entry(1)).linearGain, 0f)
        assertEquals(1f, loader.load(entry(2)).linearGain, 0f)
        assertEquals(0, reads)
    }

    @Test
    fun `本地曲目按标签折算增益`() = runTest {
        val loader = ReplayGainParameterLoader(
            trackOf = { track(1, local = true) },
            gainEnabled = { true },
            readFields = { fields("-6.02 dB", "0.99") },
        )
        assertEquals(0.5f, loader.load(entry(1)).linearGain, 0.001f)
    }

    @Test
    fun `峰值余量不足时按峰值封顶`() = runTest {
        val loader = ReplayGainParameterLoader(
            trackOf = { track(1, local = true) },
            gainEnabled = { true },
            readFields = { fields("+6.00 dB", "0.80") },
        )
        assertEquals(1f / 0.8f, loader.load(entry(1)).linearGain, 0.0001f)
    }

    @Test
    fun `无峰值标签只衰减不抬升`() = runTest {
        val loader = ReplayGainParameterLoader(
            trackOf = { track(1, local = true) },
            gainEnabled = { true },
            readFields = { fields("+6.00 dB") },
        )
        assertEquals(1f, loader.load(entry(1)).linearGain, 0f)
    }

    @Test
    fun `标签缺失返回原样且读取异常向上抛出`() = runTest {
        var fail = false
        val loader = ReplayGainParameterLoader(
            trackOf = { track(1, local = true) },
            gainEnabled = { true },
            readFields = {
                if (fail) error("读标签失败")
                fields(null)
            },
        )
        assertEquals(1f, loader.load(entry(1)).linearGain, 0f)
        fail = true
        val failure = runCatching { loader.load(entry(1)) }
        assertFalse(failure.isSuccess)
    }
}