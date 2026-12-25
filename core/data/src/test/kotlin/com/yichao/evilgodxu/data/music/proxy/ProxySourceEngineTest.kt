package com.yichao.evilgodxu.data.music.proxy

import com.yichao.evilgodxu.data.music.api.MusicQuality
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 基地址与占位符都不得吞掉或拆坏参数 */
class ProxySourceEngineTest {

    @Test
    fun `已有查询串不丢失附加参数`() {
        val action = action(url = "https://example.com/search?token=x", params = mapOf("keyword" to "{keyword}"))
        val url = ProxySourceEngine.buildUrl(action, mapOf("keyword" to "hello"))
        assertEquals("https://example.com/search?token=x&keyword=hello", url)
    }

    @Test
    fun `占位值按 URL 组件编码`() {
        val action = action(url = "https://example.com/q?q={keyword}")
        val url = ProxySourceEngine.buildUrl(action, mapOf("keyword" to "A&B#C"))
        assertEquals("https://example.com/q?q=A%26B%23C", url)
    }

    @Test
    fun `结果字段候选路径取首个非空并提取附加字段`() {
        val action = action(
            url = "https://example.com/search",
            result = ProxyResultSpec(
                title = listOf("$.name", "$.songname"),
                artist = listOf("$.artist"),
                coverUrl = listOf("$.cover", "$.cover2"),
                sourceId = listOf("$.missing", "$.song_id"),
                album = listOf("$.album"),
                extras = mapOf("index" to listOf("$.index"), "n" to listOf("$.missing", "$.n")),
            ),
        )
        val item = JSONObject(
            """{"name":"","songname":"晴天","artist":["周杰伦","方文山"],"cover":"","cover2":"https://c","song_id":"0039Mn","index":2,"n":"3","album":"叶惠美"}"""
        )
        val result = ProxySourceEngine.mapSearchResult(item, action, MusicSearchSource.QQ)!!
        assertEquals("晴天", result.title)
        assertEquals("周杰伦 / 方文山", result.artist)
        assertEquals("https://c", result.coverUrl)
        assertEquals("0039Mn", result.sourceId)
        assertEquals("叶惠美", result.album)
        assertEquals(mapOf("index" to "2", "n" to "3"), result.proxyExtras)
        val placeholders = ProxySourceEngine.placeholders(result)
        assertEquals("2", placeholders["index"])
        assertEquals("3", placeholders["n"])
        assertEquals("0039Mn", placeholders["sourceId"])
    }

    @Test
    fun `附加字段不得覆盖内置占位符`() {
        val target = NeteaseSongSearchResult(
            id = 7L,
            title = "原歌名",
            artist = "歌手",
            coverUrl = null,
            sourceId = "sid",
            proxyExtras = mapOf("title" to "伪造", "index" to "3", " " to "空键"),
        )
        val placeholders = ProxySourceEngine.placeholders(target)
        assertEquals("原歌名", placeholders["title"])
        assertEquals("3", placeholders["index"])
        assertEquals("sid", placeholders["sourceId"])
        assertTrue(" " !in placeholders)
    }

    @Test
    fun `音质映射按档位选路径且未声明档位不可用`() {
        val result = ProxyResultSpec(
            urlByQuality = mapOf(
                MusicQuality.STANDARD to listOf("$.data.audio[\"128k\"]"),
                MusicQuality.HIGH to listOf("$.data.audio[\"320k\"]"),
                MusicQuality.LOSSLESS to listOf("$.flac"),
            ),
        )
        assertEquals(listOf("\$.data.audio[\"128k\"]"), ProxySourceEngine.resolveUrlPaths(result, MusicQuality.STANDARD))
        assertEquals(listOf("\$.flac"), ProxySourceEngine.resolveUrlPaths(result, MusicQuality.LOSSLESS))
        assertNull(ProxySourceEngine.resolveUrlPaths(result, MusicQuality.HI_RES))
    }

    @Test
    fun `音质映射缺档回退通用路径 未配置时取响应体`() {
        val mapped = ProxyResultSpec(
            url = listOf("$.url"),
            urlByQuality = mapOf(MusicQuality.STANDARD to listOf("$.standard")),
        )
        assertEquals(listOf("\$.standard"), ProxySourceEngine.resolveUrlPaths(mapped, MusicQuality.STANDARD))
        assertEquals(listOf("\$.url"), ProxySourceEngine.resolveUrlPaths(mapped, MusicQuality.HIGH))
        val unmapped = ProxyResultSpec()
        assertEquals(listOf("$"), ProxySourceEngine.resolveUrlPaths(unmapped, MusicQuality.STANDARD))
        assertEquals(
            listOf("\$.url"),
            ProxySourceEngine.resolveUrlPaths(ProxyResultSpec(url = listOf("$.url")), MusicQuality.STANDARD),
        )
    }

    @Test
    fun `直链候选路径按顺序取首个非空并兼容纯文本响应`() {
        val body = JSONObject("""{"url":"","fallback":"https://ok"}""")
        assertEquals(
            "https://ok",
            ProxySourceEngine.resolveUrlOutput(body, listOf("$.url", "$.fallback")),
        )
        assertEquals("https://plain", ProxySourceEngine.resolveUrlOutput("https://plain", listOf("$")))
        assertNull(ProxySourceEngine.resolveUrlOutput(body, listOf("$.missing")))
    }

    @Test
    fun `歌手对象数组取名称字段且小于一万的数字时长按秒`() {
        val action = action(
            url = "https://example.com/search",
            result = ProxyResultSpec(
                title = listOf("$.name"),
                artist = listOf("$.ar"),
                duration = listOf("$.dt"),
                sourceId = listOf("$.id"),
            ),
        )
        val item = JSONObject(
            """{"name":"晴天","ar":[{"name":"周杰伦"},{"artistName":"方文山"},{"unknown":"x"}],"dt":269,"id":"1"}"""
        )
        val result = ProxySourceEngine.mapSearchResult(item, action, MusicSearchSource.NETEASE)!!
        assertEquals("周杰伦 / 方文山", result.artist)
        assertEquals(269_000L, result.duration)

        val millis = JSONObject("""{"name":"晴天","dt":269000,"id":"1"}""")
        assertEquals(269_000L, ProxySourceEngine.mapSearchResult(millis, action, MusicSearchSource.NETEASE)!!.duration)

        val colon = JSONObject("""{"name":"晴天","dt":"04:29","id":"1"}""")
        assertEquals(269_000L, ProxySourceEngine.mapSearchResult(colon, action, MusicSearchSource.NETEASE)!!.duration)
    }

    @Test
    fun `JSON 请求体模板递归渲染字符串占位符并正确转义`() {
        val template = """{"kw":"{keyword}","page":"{page}","n":1,"tags":["{artist}",1,true]}"""
        val rendered = ProxySourceEngine.renderJsonTemplate(
            template,
            mapOf("keyword" to "晴天\"A", "page" to "1", "artist" to "周杰伦"),
        )
        val json = JSONObject(rendered)
        assertEquals("晴天\"A", json.getString("kw"))
        assertEquals("1", json.getString("page"))
        assertEquals(1, json.getInt("n"))
        assertEquals("周杰伦", json.getJSONArray("tags").getString(0))
        assertEquals(1, json.getJSONArray("tags").getInt(1))
        assertEquals(true, json.getJSONArray("tags").getBoolean(2))
    }

    @Test
    fun `响应缓存按时间过期并淘汰最久未访问条目`() {
        ProxySourceEngine.clearResponseCache()
        ProxySourceEngine.responseCachePut("k", "v", now = 1_000L)
        assertEquals("v", ProxySourceEngine.responseCacheGet("k", now = 1_000L))
        assertEquals("v", ProxySourceEngine.responseCacheGet("k", now = 120_999L))
        assertNull(ProxySourceEngine.responseCacheGet("k", now = 121_000L))

        ProxySourceEngine.clearResponseCache()
        for (index in 0 until 65) {
            ProxySourceEngine.responseCachePut("key$index", "value$index", now = 0L)
        }
        assertNull(ProxySourceEngine.responseCacheGet("key0", now = 0L))
        assertEquals("value1", ProxySourceEngine.responseCacheGet("key1", now = 0L))
        ProxySourceEngine.clearResponseCache()
    }

    @Test
    fun `数组候选路径取首个非空数组`() {
        val body = JSONObject("""{"data":{"songs":[]},"items":[{"id":1}]}""")
        val array = ProxySourceEngine.resolveArray(body, listOf("$.data.songs", "$.items"))!!
        assertEquals(1, array.length())
        assertNull(ProxySourceEngine.resolveArray(body, listOf("$.data.songs")))
    }

    private fun action(
        url: String,
        method: String = "GET",
        params: Map<String, String> = emptyMap(),
        query: Map<String, String> = emptyMap(),
        result: ProxyResultSpec = ProxyResultSpec(),
    ) = ProxyActionSpec(
        method = method,
        url = url,
        params = params,
        query = query,
        headers = emptyMap(),
        qualities = emptyMap(),
        result = result,
    )
}