package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.panel.candidateQueries
import com.yichao.evilgodxu.core.data.panel.rankTrackCandidates
import com.yichao.evilgodxu.core.data.panel.titleVariants
import com.yichao.evilgodxu.core.data.panel.trackCandidateScore
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 歌词/封面刷新候选的相关度过滤与排序 */
class SearchCandidateRankTest {

    private fun song(id: Long, title: String, artist: String, duration: Long = 0L) = NeteaseSongSearchResult(
        id = id,
        title = title,
        artist = artist,
        coverUrl = "https://example.com/$id.jpg",
        duration = duration,
    )

    @Test
    fun `标题毫不相关的候选被过滤`() {
        val results = listOf(
            song(1, "晴天", "周杰伦"),
            song(2, "可惜不是你", "梁静茹"),
            song(3, "遇见", "孙燕姿"),
        )
        assertEquals(listOf(1L), rankTrackCandidates("晴天", "周杰伦", results).map { it.id })
    }

    @Test
    fun `空白标题不会放行全部候选`() {
        val results = listOf(song(1, "晴天", "周杰伦"), song(2, "遇见", "孙燕姿"))
        assertEquals(emptyList<Long>(), rankTrackCandidates("", "周杰伦", results).map { it.id })
        assertEquals(emptyList<Long>(), rankTrackCandidates("   ", "", results).map { it.id })
    }

    @Test
    fun `过短标题不因包含关系误匹配`() {
        val results = listOf(song(1, "晴天娃娃", "某人"), song(2, "晴天", "周杰伦"))
        assertEquals(listOf(2L), rankTrackCandidates("晴天", "周杰伦", results).map { it.id })
        assertEquals(emptyList<Long>(), rankTrackCandidates("晴", "", results).map { it.id })
    }

    @Test
    fun `括号版本后缀忽略但同名原版排前`() {
        val results = listOf(
            song(1, "晴天 (Live)", "周杰伦"),
            song(2, "晴天", "周杰伦"),
            song(3, "晴天 (伴奏)", "某人"),
        )
        assertEquals(listOf(2L, 1L, 3L), rankTrackCandidates("晴天", "周杰伦", results).map { it.id })
    }

    @Test
    fun `歌手与时长更接近的候选排前`() {
        val results = listOf(
            song(1, "Lemon", "Other Singer", duration = 90_000L),
            song(2, "Lemon", "米津玄師", duration = 255_000L),
        )
        assertEquals(
            listOf(2L, 1L),
            rankTrackCandidates("Lemon", "米津玄師", results, durationMs = 254_000L).map { it.id },
        )
    }

    @Test
    fun `歌手与歌名合写的结果也能匹配`() {
        val results = listOf(
            song(1, "周杰伦 - 晴天", "周杰伦"),
            song(2, "十年", "陈奕迅"),
        )
        assertEquals(listOf(1L), rankTrackCandidates("晴天", "周杰伦", results).map { it.id })
    }

    @Test
    fun `正标题含 live 词不视为现场版`() {
        val results = listOf(
            song(1, "Live Forever", "Oasis"),
            song(2, "Live Forever (Live)", "Oasis"),
        )
        // 原版不应因正标题里的 live 被当成现场版而排在现场版之后
        assertEquals(listOf(1L, 2L), rankTrackCandidates("Live Forever", "Oasis", results).map { it.id })
    }

    @Test
    fun `与标题无关的分数为 null`() {
        assertNull(trackCandidateScore("晴天", "周杰伦", 0L, song(1, "遇见", "孙燕姿")))
    }

    @Test
    fun `带版本标记的目标优先同类版本`() {
        val results = listOf(
            song(1, "晴天", "周杰伦"),
            song(2, "晴天 (DJ版)", "DJ阿哲"),
            song(3, "晴天 (Live)", "周杰伦"),
        )
        assertEquals(
            listOf(2L, 1L, 3L),
            rankTrackCandidates("晴天 (DJ版)", "周杰伦", results).map { it.id },
        )
    }

    @Test
    fun `标题尾部紧贴版本词也能匹配并降权`() {
        val results = listOf(
            song(1, "晴天Remix", "某人"),
            song(2, "遇见", "孙燕姿"),
        )
        assertEquals(listOf(1L), rankTrackCandidates("晴天", "周杰伦", results).map { it.id })
        assertTrue("晴天" in titleVariants("晴天Remix"))
    }

    @Test
    fun `连字符版本后缀可识别且同类版本排前`() {
        val results = listOf(
            song(1, "晴天", "周杰伦"),
            song(2, "晴天 - Live", "周杰伦"),
        )
        assertEquals(
            listOf(2L, 1L),
            rankTrackCandidates("晴天 - Live", "周杰伦", results).map { it.id },
        )
    }

    @Test
    fun `严格匹配为空时保留宽松候选供手动挑选`() {
        val results = listOf(
            song(1, "晴天娃娃", "某人"),
            song(2, "另一首", "周杰伦"),
        )
        assertEquals(
            listOf(2L, 1L),
            rankTrackCandidates("晴天", "周杰伦", results).map { it.id },
        )
    }

    @Test
    fun `带版本词曲目追加版本查询词`() {
        assertEquals(
            listOf("晴天 (DJ版) 周杰伦", "晴天 (DJ版)", "晴天 DJ版 周杰伦"),
            candidateQueries("晴天 (DJ版)", "周杰伦"),
        )
        assertEquals(
            listOf("Lemon 米津玄師", "Lemon"),
            candidateQueries("Lemon", "米津玄師"),
        )
    }
}