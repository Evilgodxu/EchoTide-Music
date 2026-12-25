package com.yichao.evilgodxu.data.music.proxy

import com.yichao.evilgodxu.data.music.api.MusicQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 新规范语法解析：默认 GET、候选路径、按音质映射与附加字段 */
class ProxySourceParserTest {

    @Test
    fun `省略 method 默认 GET 并解析候选路径与音质映射`() {
        val parsed = ProxySourceParser.parse(
            """
            {
              "name": "测试源",
              "version": "1.0.0",
              "platforms": {
                "bd": {
                  "name": "波点",
                  "search": {
                    "url": "https://example.com/search",
                    "params": { "kw": "{keyword}" },
                    "result": {
                      "list": ["$.data.songs", "$.data"],
                      "title": "$.name",
                      "extras": { "index": "$.index" }
                    }
                  },
                  "url": {
                    "url": "https://example.com/play",
                    "result": {
                      "url": {
                        "standard": "$.data.audio[\"128k\"]",
                        "lossless": ["$.flac", "$.data.audio.flac"]
                      }
                    }
                  }
                }
              }
            }
            """.trimIndent()
        )
        val spec = (parsed as ProxyParseResult.Success).spec
        val platform = spec.platforms.getValue("bd")
        val search = platform.search!!
        assertEquals("GET", search.method)
        assertEquals(listOf("\$.data.songs", "\$.data"), search.result.list)
        assertEquals(listOf("\$.index"), search.result.extras.getValue("index"))
        val url = platform.url!!
        assertEquals(
            listOf("\$.data.audio[\"128k\"]"),
            url.result.urlByQuality.getValue(MusicQuality.STANDARD),
        )
        assertEquals(
            listOf("\$.flac", "\$.data.audio.flac"),
            url.result.urlByQuality.getValue(MusicQuality.LOSSLESS),
        )
        assertTrue(url.result.url.isEmpty())
    }

    @Test
    fun `显式 POST 保持原值且单字符串路径仍可用`() {
        val parsed = ProxySourceParser.parse(
            """
            {
              "name": "表单源",
              "platforms": {
                "wy": {
                  "url": {
                    "method": "POST",
                    "url": "https://example.com/play",
                    "params": { "id": "{sourceId}" },
                    "result": { "url": "$.url" }
                  }
                }
              }
            }
            """.trimIndent()
        )
        val action = (parsed as ProxyParseResult.Success).spec.platforms.getValue("wy").url!!
        assertEquals("POST", action.method)
        assertTrue(action.isPost)
        assertEquals(listOf("\$.url"), action.result.url)
    }

    @Test
    fun `声明 json 请求体且省略 method 按 POST 并保留模板`() {
        val parsed = ProxySourceParser.parse(
            """
            {
              "name": "JSON 源",
              "platforms": {
                "custom": {
                  "name": "自定义",
                  "search": {
                    "url": "https://example.com/api/search",
                    "json": { "kw": "{keyword}", "page": "{page}", "extra": { "n": 1 } },
                    "result": { "list": "$.data", "title": "$.name" }
                  }
                }
              }
            }
            """.trimIndent()
        )
        val action = (parsed as ProxyParseResult.Success).spec.platforms.getValue("custom").search!!
        assertEquals("POST", action.method)
        assertTrue(action.isPost)
        assertTrue(action.jsonBody!!.contains("\"{keyword}\""))
        assertEquals(listOf("\$.data"), action.result.list)
    }

    @Test
    fun `自定义平台缺 name 或 search 仍整份失败`() {
        val missingName = ProxySourceParser.parse(
            """{"name":"a","platforms":{"custom":{"search":{"url":"https://x"}}}}"""
        )
        assertTrue(missingName is ProxyParseResult.Failure)
        val missingSearch = ProxySourceParser.parse(
            """{"name":"a","platforms":{"custom":{"name":"自定义"}}}"""
        )
        assertTrue(missingSearch is ProxyParseResult.Failure)
    }
}