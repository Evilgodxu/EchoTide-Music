package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.api.NeteaseMusicApi
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import org.junit.Assert.assertEquals
import org.junit.Test

/** 网易搜索结果的相关性过滤与重排 */
class NeteaseSearchRankTest {

    private fun song(id: Long, title: String, artist: String) =
        NeteaseSongSearchResult(id = id, title = title, artist = artist, coverUrl = null)

    @Test
    fun `标题与歌手都不沾关键词的热歌被过滤`() {
        val results = listOf(
            song(1, "晴天", "舟子"),
            song(2, "可惜不是你", "梁静茹"),
            song(3, "遇见", "孙燕姿"),
            song(4, "晴天 (女声版))", "GYBeat"),
        )
        assertEquals(listOf(1L, 4L), NeteaseMusicApi.rankSearchResults(results, "晴天").map { it.id })
    }

    @Test
    fun `歌手命中搜索词时保留`() {
        val results = listOf(
            song(1, "稻香", "周杰伦"),
            song(2, "可惜不是你", "梁静茹"),
        )
        assertEquals(listOf(1L), NeteaseMusicApi.rankSearchResults(results, "周杰伦").map { it.id })
    }

    @Test
    fun `搜索词包含歌名时保留`() {
        val results = listOf(
            song(1, "晴天", "Jay"),
            song(2, "十年", "陈奕迅"),
        )
        assertEquals(listOf(1L), NeteaseMusicApi.rankSearchResults(results, "周杰伦晴天").map { it.id })
    }

    @Test
    fun `多关键词任一命中即可`() {
        val results = listOf(
            song(1, "晴天", "周杰伦"),
            song(2, "起风了", "买辣椒也用券"),
        )
        assertEquals(listOf(1L), NeteaseMusicApi.rankSearchResults(results, "周杰伦 晴天").map { it.id })
    }

    @Test
    fun `同名翻唱仍排在同名条目之后`() {
        val results = listOf(
            song(1, "晴天 (女声版)", "GYBeat"),
            song(2, "晴天", "舟子"),
        )
        assertEquals(listOf(2L, 1L), NeteaseMusicApi.rankSearchResults(results, "晴天").map { it.id })
    }

    @Test
    fun `作品名搜索无命中时保留平台原结果`() {
        val results = listOf(
            song(1, "ホロウ", "シユイ"),
            song(2, "スピラ", "sekai"),
            song(3, "Demon Lord 2099", "加藤達也"),
        )
        assertEquals(
            listOf(1L, 2L, 3L),
            NeteaseMusicApi.rankSearchResults(results, "魔王2099").map { it.id },
        )
    }

    @Test
    fun `搜索词没有有效关键词时不过滤`() {
        val results = listOf(
            song(1, "晴天", "舟子"),
            song(2, "可惜不是你", "梁静茹"),
        )
        assertEquals(listOf(1L, 2L), NeteaseMusicApi.rankSearchResults(results, "??").map { it.id })
    }

    @Test
    fun `搜索词明确指定版本时同类版本排在原版前`() {
        val results = listOf(
            song(1, "晴天", "周杰伦"),
            song(2, "晴天 (Remix)", "某人"),
        )
        assertEquals(listOf(2L, 1L), NeteaseMusicApi.rankSearchResults(results, "晴天 remix").map { it.id })
    }

    @Test
    fun `搜索词指定现场版时现场版不再被降权`() {
        val results = listOf(
            song(1, "晴天", "周杰伦"),
            song(2, "晴天 (Live)", "周杰伦"),
        )
        assertEquals(listOf(2L, 1L), NeteaseMusicApi.rankSearchResults(results, "晴天 live").map { it.id })
    }
}