package com.yichao.evilgodxu.data.music.metadata

import com.yichao.evilgodxu.data.music.model.MusicTrack
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 跳过标记须随内容版本失效 */
class CoverSkipRegistryTest {

    private companion object {
        const val AUDIO_URI = "content://media/external/audio/media/1"
        const val FIRST_VERSION_MS = 1_000L
        const val REWRITTEN_VERSION_MS = 2_000L
    }

    @After
    fun tearDown() {
        // 单例跨用例共享，逐个清理
        CoverSkipRegistry.clear()
    }

    private fun track(fileModifiedMs: Long = FIRST_VERSION_MS) = MusicTrack(
        id = 1L,
        path = "/music/a.flac",
        audioUri = AUDIO_URI,
        title = "曲目",
        artist = "歌手",
        duration = 180_000L,
        albumId = 1L,
        fileModifiedMs = fileModifiedMs,
    )

    @Test
    fun `未标记的曲目不跳过`() {
        assertFalse(CoverSkipRegistry.isSkipped(track()))
    }

    @Test
    fun `标记后同一曲目跳过`() {
        CoverSkipRegistry.markSkipped(track())
        assertTrue(CoverSkipRegistry.isSkipped(track()))
    }

    @Test
    fun `曲目内容版本变化后重新取图`() {
        CoverSkipRegistry.markSkipped(track(FIRST_VERSION_MS))
        // 内容版本变则视为新内容
        assertFalse(CoverSkipRegistry.isSkipped(track(REWRITTEN_VERSION_MS)))
    }

    @Test
    fun `不同曲目互不影响`() {
        CoverSkipRegistry.markSkipped(track())
        val other = track().copy(id = 2L, audioUri = "content://media/external/audio/media/2")
        assertFalse(CoverSkipRegistry.isSkipped(other))
    }

    @Test
    fun `封面重写清空标记`() {
        CoverSkipRegistry.markSkipped(track())
        CoverSkipRegistry.clear()
        assertFalse(CoverSkipRegistry.isSkipped(track()))
    }

    @Test
    fun `按地址清标记只放行该曲目`() {
        CoverSkipRegistry.markSkipped(track())
        val other = track().copy(id = 2L, audioUri = "content://media/external/audio/media/2")
        CoverSkipRegistry.markSkipped(other)
        // 在线曲缓存内嵌封面后只解除本曲的跳过标记
        CoverSkipRegistry.clear(AUDIO_URI)
        assertFalse(CoverSkipRegistry.isSkipped(track()))
        assertTrue(CoverSkipRegistry.isSkipped(other))
    }
}
