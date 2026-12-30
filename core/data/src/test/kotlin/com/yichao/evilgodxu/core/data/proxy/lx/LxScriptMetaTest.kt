package com.yichao.evilgodxu.core.data.proxy.lx

import org.junit.Assert.assertEquals
import org.junit.Test

class LxScriptMetaTest {

    @Test
    fun `解析头部元数据字段`() {
        val script = """
            /*!
             * @name 聚合API接口 (CF)
             * @description v3
             * @version 3
             * @author lerd
             * @homepage https://example.com/
             */
            console.log('x')
        """.trimIndent()
        val meta = parseLxScriptMeta(script)
        assertEquals("聚合API接口 (CF)", meta.name)
        assertEquals("v3", meta.description)
        assertEquals("3", meta.version)
        assertEquals("lerd", meta.author)
        assertEquals("https://example.com/", meta.homepage)
    }

    @Test
    fun `缺少头部注释时字段留空`() {
        val meta = parseLxScriptMeta("globalThis.lx.send()")
        assertEquals("", meta.name)
        assertEquals("", meta.version)
    }
}
