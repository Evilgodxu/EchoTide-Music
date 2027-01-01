package com.yichao.evilgodxu.core.data.playback.store

import com.yichao.evilgodxu.core.model.LyricLine
import com.yichao.evilgodxu.core.model.MusicTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackRestorerTest {

    private val playlist = listOf(track(1L), track(2L), track(3L))

    private fun track(id: Long, lyrics: List<LyricLine> = emptyList()) = MusicTrack(
        id = id,
        path = "/music/$id.flac",
        audioUri = "file:///music/$id.flac",
        title = "曲目$id",
        artist = "歌手",
        duration = 180_000L,
        albumId = 1L,
        lyricLines = lyrics,
    )

    @Test
    fun `DataStore 保存地址优先于首帧预置镜像曲目`() {
        val resolved = resolveRestoredCurrent(playlist, "file:///music/3.flac", playlist[0])

        assertEquals(2, resolved?.first)
        assertEquals(3L, resolved?.second?.id)
    }

    @Test
    fun `保存地址不在列表时回退预置曲目并保留同曲歌词`() {
        val lines = listOf(LyricLine(0L, "首帧歌词"))
        val seeded = track(2L, lyrics = lines)
        val resolved = resolveRestoredCurrent(playlist, "file:///music/missing.flac", seeded)

        assertEquals(1, resolved?.first)
        assertEquals(2L, resolved?.second?.id)
        assertEquals(lines, resolved?.second?.lyricLines)
    }

    @Test
    fun `保存地址命中其他曲目时不串用预置歌词`() {
        val seeded = track(1L, lyrics = listOf(LyricLine(0L, "第一首歌词")))
        val resolved = resolveRestoredCurrent(playlist, "file:///music/3.flac", seeded)

        assertEquals(2, resolved?.first)
        assertEquals(3L, resolved?.second?.id)
        assertEquals(emptyList<LyricLine>(), resolved?.second?.lyricLines)
    }

    @Test
    fun `无保存地址且无预置曲目时落到首项`() {
        val resolved = resolveRestoredCurrent(playlist, null, null)

        assertEquals(0, resolved?.first)
        assertEquals(1L, resolved?.second?.id)
    }

    @Test
    fun `列表为空时返回空结果供扫描后重建`() {
        assertNull(resolveRestoredCurrent(emptyList(), "file:///music/1.flac", playlist[0]))
    }
}
