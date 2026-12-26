package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.playback.state.musicTrackMatchesSource
import com.yichao.evilgodxu.core.model.MusicTrack
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 外部打开音频先查曲库：按归一化标题、艺术家与扩展名匹配，同名不同格式互不命中 */
class ExternalTrackMatchTest {

    private fun track(
        title: String = "晴天",
        artist: String = "周杰伦",
        path: String = "/storage/emulated/0/Music/01.flac",
        audioUri: String = "content://media/external/audio/media/1",
        isOnlinePlay: Boolean = false,
    ) = MusicTrack(
        id = 1L,
        path = path,
        audioUri = audioUri,
        title = title,
        artist = artist,
        duration = 269_000L,
        albumId = 0L,
        isOnlinePlay = isOnlinePlay,
    )

    @Test
    fun `标题艺术家与扩展名相同即命中`() {
        assertTrue(musicTrackMatchesSource(track(), "晴天", "周杰伦", "flac"))
    }

    @Test
    fun `同名同艺术家不同格式不命中`() {
        assertFalse(musicTrackMatchesSource(track(), "晴天", "周杰伦", "mp3"))
    }

    @Test
    fun `标题大小写与标点差异归一后仍命中`() {
        assertTrue(musicTrackMatchesSource(track(title = "Hello, World!", artist = "Adele"), "hello world", "adele", "flac"))
    }

    @Test
    fun `在线播放条目不算曲库已有`() {
        val online = track(path = "", audioUri = "https://example.com/song.flac", isOnlinePlay = true)
        assertFalse(musicTrackMatchesSource(online, "晴天", "周杰伦", "flac"))
    }

    @Test
    fun `URI 扩展名忽略查询串`() {
        assertTrue(
            musicTrackMatchesSource(
                track(path = "", audioUri = "https://example.com/song.FLAC?token=abc"),
                "晴天", "周杰伦", "flac",
            )
        )
    }
}