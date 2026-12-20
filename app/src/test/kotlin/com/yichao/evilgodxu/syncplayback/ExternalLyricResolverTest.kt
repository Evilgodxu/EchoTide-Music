package com.yichao.evilgodxu.syncplayback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// 外部歌词读取：显式歌词字段优先，兼容动态歌词把歌词写进标题的模式
class ExternalLyricResolverTest {

    private fun input(
        packageName: String = "com.netease.cloudmusic",
        title: String,
        artist: String,
        album: String = "",
        mediaId: String = "",
        durationMs: Long = 0L,
        extraLyric: String? = null,
    ) = RawExternalMetadata(
        packageName = packageName,
        title = title,
        artist = artist,
        album = album,
        mediaId = mediaId,
        durationMs = durationMs,
        extraLyric = extraLyric,
    )

    @Test
    fun `普通元数据保持歌名歌手且无歌词`() {
        val resolved = ExternalLyricResolver().resolve(
            input(title = "晴天", artist = "周杰伦", durationMs = 269_000L)
        )
        assertEquals("晴天", resolved.title)
        assertEquals("周杰伦", resolved.artist)
        assertNull(resolved.lyricLine)
    }

    @Test
    fun `同歌手同时长下标题变化识别为动态歌词并保留真实歌名`() {
        val resolver = ExternalLyricResolver()
        resolver.resolve(input(title = "晴天", artist = "周杰伦", durationMs = 269_000L))

        val lyric = resolver.resolve(
            input(title = "故事的小黄花", artist = "周杰伦", durationMs = 269_000L)
        )
        assertEquals("晴天", lyric.title)
        assertEquals("周杰伦", lyric.artist)
        assertEquals("故事的小黄花", lyric.lyricLine)

        val next = resolver.resolve(
            input(title = "从出生那年就飘着", artist = "周杰伦", durationMs = 269_000L)
        )
        assertEquals("晴天", next.title)
        assertEquals("从出生那年就飘着", next.lyricLine)

        val restored = resolver.resolve(
            input(title = "晴天", artist = "周杰伦", durationMs = 269_000L)
        )
        assertEquals("晴天", restored.title)
        assertNull(restored.lyricLine)
    }

    @Test
    fun `车企歌词模式从歌手字段还原歌名并取出当前歌词`() {
        val resolver = ExternalLyricResolver()
        resolver.resolve(
            input(packageName = "com.tencent.qqmusic", title = "晴天", artist = "周杰伦", durationMs = 269_000L)
        )

        val lyric = resolver.resolve(
            input(
                packageName = "com.tencent.qqmusic",
                title = "故事的小黄花",
                artist = "晴天-周杰伦",
                durationMs = 269_000L,
            )
        )
        assertEquals("晴天", lyric.title)
        assertEquals("周杰伦", lyric.artist)
        assertEquals("故事的小黄花", lyric.lyricLine)
    }

    @Test
    fun `歌手字段含歌名时正确拆分且不误当歌词`() {
        val resolved = ExternalLyricResolver().resolve(
            input(
                packageName = "com.tencent.qqmusic",
                title = "Mojito",
                artist = "Mojito-周杰伦",
                durationMs = 185_000L,
            )
        )
        assertEquals("Mojito", resolved.title)
        assertEquals("周杰伦", resolved.artist)
        assertNull(resolved.lyricLine)
    }

    @Test
    fun `带连字符的普通歌手名不会被误拆`() {
        val resolved = ExternalLyricResolver().resolve(
            input(title = "有一种悲伤", artist = "A-Lin", durationMs = 238_000L)
        )
        assertEquals("有一种悲伤", resolved.title)
        assertEquals("A-Lin", resolved.artist)
        assertNull(resolved.lyricLine)
    }

    @Test
    fun `显式歌词字段优先且自动清理时间戳`() {
        val resolver = ExternalLyricResolver()
        val first = resolver.resolve(
            input(
                title = "晴天",
                artist = "周杰伦",
                durationMs = 269_000L,
                extraLyric = "[00:12.34]故事的小黄花",
            )
        )
        assertEquals("故事的小黄花", first.lyricLine)

        val second = resolver.resolve(
            input(
                title = "晴天",
                artist = "周杰伦",
                durationMs = 269_000L,
                extraLyric = "从出生那年就飘着",
            )
        )
        assertEquals("从出生那年就飘着", second.lyricLine)
    }

    @Test
    fun `歌词字段与歌名或歌手相同时忽略`() {
        val resolver = ExternalLyricResolver()
        val sameAsTitle = resolver.resolve(
            input(title = "晴天", artist = "周杰伦", durationMs = 269_000L, extraLyric = "晴天")
        )
        assertNull(sameAsTitle.lyricLine)

        val sameAsArtist = resolver.resolve(
            input(title = "七里香", artist = "周杰伦", durationMs = 299_000L, extraLyric = "周杰伦")
        )
        assertNull(sameAsArtist.lyricLine)
    }

    @Test
    fun `动态歌词期间时长变化切歌会退出动态模式`() {
        val resolver = ExternalLyricResolver()
        resolver.resolve(input(title = "晴天", artist = "周杰伦", durationMs = 269_000L))
        resolver.resolve(input(title = "故事的小黄花", artist = "周杰伦", durationMs = 269_000L))

        val nextTrack = resolver.resolve(
            input(title = "七里香", artist = "周杰伦", durationMs = 299_000L)
        )
        assertEquals("七里香", nextTrack.title)
        assertEquals("周杰伦", nextTrack.artist)
        assertNull(nextTrack.lyricLine)
    }
}