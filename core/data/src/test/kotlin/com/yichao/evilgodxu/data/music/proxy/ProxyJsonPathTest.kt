package com.yichao.evilgodxu.data.music.proxy

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** JSONPath 子集：点字段、数字下标与带引号的字符串键 */
class ProxyJsonPathTest {

    private val root = JSONObject(
        """
        {
          "data": {
            "list": [{"name": "a"}, {"name": "b"}],
            "播放链接": {"无损FLAC": "https://flac", "OGG 320": "https://ogg"},
            "a.b": {"c": 1},
            "quote\"key": "q"
          }
        }
        """.trimIndent()
    )

    @Test
    fun `点路径与数字下标`() {
        assertEquals("b", ProxyJsonPath.resolve(root, "$.data.list[1].name"))
        assertEquals("b", ProxyJsonPath.resolve(root, "data.list[1].name"))
        assertEquals(root, ProxyJsonPath.resolve(root, "$"))
    }

    @Test
    fun `方括号字符串键支持空格点号与单双引号`() {
        assertEquals("https://ogg", ProxyJsonPath.resolve(root, "$.data.播放链接[\"OGG 320\"]"))
        assertEquals("https://flac", ProxyJsonPath.resolve(root, "\$.data['播放链接'][\"无损FLAC\"]"))
        assertEquals(1, ProxyJsonPath.resolve(root, "$[\"data\"][\"a.b\"].c"))
        assertEquals("q", ProxyJsonPath.resolve(root, "$.data[\"quote\\\"key\"]"))
    }

    @Test
    fun `纯字符串响应按根路径返回`() {
        assertEquals("https://direct", ProxyJsonPath.resolve("https://direct", "$"))
    }

    @Test
    fun `缺失字段或非法路径返回 null`() {
        assertNull(ProxyJsonPath.resolve(root, "$.data.missing"))
        assertNull(ProxyJsonPath.resolve(root, "$.data.list[5].name"))
        assertNull(ProxyJsonPath.resolve(root, "$.data[\"未闭合]"))
        assertNull(ProxyJsonPath.resolve(root, "$.data[-1]"))
        assertNull(ProxyJsonPath.resolve(root, "$.data[abc]"))
        assertNull(ProxyJsonPath.resolve(root, ""))
        assertNull(ProxyJsonPath.resolve(null, "$.data"))
    }
}