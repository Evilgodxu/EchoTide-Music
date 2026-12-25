package com.yichao.evilgodxu.data.music.playback.artwork

import com.yichao.evilgodxu.data.music.metadata.CoverBackgroundColors
import com.yichao.evilgodxu.data.music.model.ArgbColor
import com.yichao.evilgodxu.data.music.model.MusicTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 落盘背景取色：只回给同源曲目，避免切歌后旧色闪帧 */
class SavedBackgroundColorTest {

    private fun track(id: Long) = MusicTrack(
        id = id,
        path = "/music/$id.flac",
        audioUri = "file:///music/$id.flac",
        title = "曲目$id",
        artist = "歌手",
        duration = 180_000L,
        albumId = 1L,
    )

    private val colors = CoverBackgroundColors(
        top = ArgbColor(0xFF112233.toInt()),
        middle = ArgbColor(0xFF445566.toInt()),
        bottom = ArgbColor(0xFF778899.toInt()),
    )

    @Test
    fun `同源曲目返回落盘取色`() {
        val saved = SavedBackgroundColor(uri = "file:///music/1.flac", colors = colors)

        assertEquals(colors, saved.colorsFor(track(1L)))
    }

    @Test
    fun `不同源曲目或无取色时返回空`() {
        val saved = SavedBackgroundColor(uri = "file:///music/1.flac", colors = colors)

        assertNull(saved.colorsFor(track(2L)))
        assertNull(saved.colorsFor(null))
        assertNull(SavedBackgroundColor(uri = "file:///music/1.flac", colors = null).colorsFor(track(1L)))
    }
}