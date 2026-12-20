package com.yichao.evilgodxu.syncplayback

import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// 同步播放找歌：查询收敛、本地曲库过滤与在线候选排序
class SyncTrackMatcherTest {

    private fun localTrack(id: Long, title: String, artist: String, durationMs: Long = 0L) = MusicTrack(
        id = id,
        path = "/storage/emulated/0/Music/$id.flac",
        audioUri = "",
        title = title,
        artist = artist,
        duration = durationMs,
        albumId = 0L,
    )

    private fun onlineOnlyTrack(id: Long, title: String, artist: String, durationMs: Long = 0L) = MusicTrack(
        id = id,
        path = "",
        audioUri = "https://example.com/$id.mp3",
        title = title,
        artist = artist,
        duration = durationMs,
        albumId = 0L,
    )

    private fun onlineSong(id: Long, title: String, artist: String, duration: Long = 0L) = NeteaseSongSearchResult(
        id = id,
        title = title,
        artist = artist,
        coverUrl = null,
        duration = duration,
    )

    @Test
    fun `查询字段去除首尾空白并纠正负时长`() {
        val query = buildSyncMatchQuery("  晴天 ", " 周杰伦 ", -5L)
        assertEquals("晴天", query.title)
        assertEquals("周杰伦", query.artist)
        assertEquals(0L, query.durationMs)
        assertEquals(true, query.isUsable)
    }

    @Test
    fun `空标题查询不可用`() {
        assertEquals(false, buildSyncMatchQuery(null, "周杰伦", 0L).isUsable)
        assertEquals(false, buildSyncMatchQuery("   ", "周杰伦", 0L).isUsable)
    }

    @Test
    fun `本地匹配选中曲库中标题歌手更一致的文件`() {
        val tracks = listOf(
            localTrack(1, "十年", "陈奕迅"),
            localTrack(2, "晴天", "翻唱歌手", durationMs = 200_000L),
            localTrack(3, "晴天", "周杰伦", durationMs = 269_000L),
            localTrack(4, "晴天娃娃", "某人"),
        )
        val query = buildSyncMatchQuery("晴天", "周杰伦", 269_000L)

        val matched = matchLocalTrack(tracks, query)

        assertEquals(3L, matched?.id)
    }

    @Test
    fun `本地匹配跳过仅在线源与空标题曲目`() {
        val tracks = listOf(
            onlineOnlyTrack(1, "晴天", "周杰伦"),
            localTrack(2, "", "周杰伦"),
            localTrack(3, "晴天", "其他歌手"),
        )
        val query = buildSyncMatchQuery("晴天", "周杰伦", 0L)

        assertEquals(3L, matchLocalTrack(tracks, query)?.id)
    }

    @Test
    fun `本地匹配无相关曲目或查询不可用返回空`() {
        val tracks = listOf(localTrack(1, "十年", "陈奕迅"), localTrack(2, "遇见", "孙燕姿"))

        assertNull(matchLocalTrack(tracks, buildSyncMatchQuery("晴天", "周杰伦", 0L)))
        assertNull(matchLocalTrack(tracks, buildSyncMatchQuery("", "周杰伦", 0L)))
        assertNull(matchLocalTrack(emptyList(), buildSyncMatchQuery("十年", "陈奕迅", 0L)))
    }

    @Test
    fun `在线候选合并排序后取最可信的一首`() {
        val candidates = listOf(
            onlineSong(1, "Lemon", "Other Singer", duration = 90_000L),
            onlineSong(2, "Lemon", "米津玄師", duration = 255_000L),
            onlineSong(3, "完全不相关", "某人"),
        )
        val query = buildSyncMatchQuery("Lemon", "米津玄師", 254_000L)

        assertEquals(2L, rankOnlineSyncCandidates(candidates, query)?.id)
    }

    @Test
    fun `在线候选为空或查询不可用返回空`() {
        val query = buildSyncMatchQuery("晴天", "周杰伦", 0L)

        assertNull(rankOnlineSyncCandidates(emptyList(), query))
        assertNull(rankOnlineSyncCandidates(listOf(onlineSong(1, "晴天", "周杰伦")), buildSyncMatchQuery("", "", 0L)))
        assertNull(rankOnlineSyncCandidates(listOf(onlineSong(1, "十年", "陈奕迅")), query))
    }
}