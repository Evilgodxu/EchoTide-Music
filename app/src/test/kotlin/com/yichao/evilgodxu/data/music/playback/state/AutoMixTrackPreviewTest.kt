package com.yichao.evilgodxu.data.music.playback.state
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.TrackSwitchKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoMixTrackPreviewTest {

    private fun track(id: Long) = MusicTrack(
        id = id,
        path = "/music/$id.flac",
        audioUri = "file:///music/$id.flac",
        title = "曲目$id",
        artist = "歌手",
        duration = 180_000L,
        albumId = 1L,
    )

    @Test
    fun `预览只替换展示曲目而不改变真实当前曲与切换类型`() {
        val preview = AutoMixTrackPreview()
        val a = track(1)
        val b = track(2)
        preview.show(b)

        assertEquals(b, preview.displayTrack(a))
        assertEquals(TrackSwitchKind.Next, preview.switchKind(TrackSwitchKind.Select))
        assertEquals(b, preview.track)
    }

    @Test
    fun `状态流随预览写入与撤销同步`() {
        val preview = AutoMixTrackPreview()
        val a = track(1)
        val b = track(2)

        preview.show(b)
        assertEquals(b, preview.state.value)
        preview.onCurrentTrackChanged(a, b)
        assertNull(preview.state.value)
    }

    @Test
    fun `正式换到 B 或手动切到别的曲都会撤销预览且中止时回到 A`() {
        val preview = AutoMixTrackPreview()
        val a = track(1)
        val b = track(2)
        val c = track(3)

        preview.show(b)
        preview.onCurrentTrackChanged(a, b)
        assertNull(preview.track)
        assertEquals(b, preview.displayTrack(b))
        assertEquals(TrackSwitchKind.Select, preview.switchKind(TrackSwitchKind.Select))

        preview.show(b)
        preview.show(null) // 混音中止
        assertEquals(a, preview.displayTrack(a))

        preview.show(b)
        preview.onCurrentTrackChanged(a, c) // 手动切到 C
        assertNull(preview.track)
        assertEquals(c, preview.displayTrack(c))
    }
}
