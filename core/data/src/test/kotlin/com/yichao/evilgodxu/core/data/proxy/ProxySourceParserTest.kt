package com.yichao.evilgodxu.core.data.proxy

import com.yichao.evilgodxu.core.data.api.MusicQuality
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

    @Test
    fun `洛雪 JS 音源按脚本头解析为 lx 音源并登记内置平台`() {
        val script = """
            /*!
             * @name 聚合API接口 (CF)
             * @description v3
             * @version 3
             * @author lerd
             */
            let{EVENT_NAMES:n,request:b,on,send:y}=globalThis.lx;on(n.request,()=>Promise.resolve(''));
        """.trimIndent()
        val spec = (ProxySourceParser.parse(script) as ProxyParseResult.Success).spec
        assertTrue(spec.lxScript)
        assertEquals("聚合API接口 (CF)", spec.name)
        assertEquals("3", spec.version)
        assertEquals(setOf("wy", "qq", "kg", "kw"), spec.platforms.keys)
        assertTrue(spec.platforms.values.none { it.hasAnyAction })
        assertEquals(script, spec.rawJson)
    }

    @Test
    fun `混淆脚本无明文 lx 标识时按头部注释识别`() {
        val script = """
            /**
             * @name 野草
             * @version 1
             */
            (function(){var a=globalThis['\x6c\x78'];})();
        """.trimIndent()
        val spec = (ProxySourceParser.parse(script) as ProxyParseResult.Success).spec
        assertTrue(spec.lxScript)
        assertEquals("野草", spec.name)
    }

    @Test
    fun `既非 JSON 也无脚本特征的文本仍按解析失败处理`() {
        val parsed = ProxySourceParser.parse("hello world")
        assertTrue(parsed is ProxyParseResult.Failure)
    }
}