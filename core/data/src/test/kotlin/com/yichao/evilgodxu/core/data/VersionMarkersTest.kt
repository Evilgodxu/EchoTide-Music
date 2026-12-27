package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.api.TrackVersionKind
import com.yichao.evilgodxu.core.data.api.coreTitleOf
import com.yichao.evilgodxu.core.data.api.versionKindsOf
import com.yichao.evilgodxu.core.data.api.versionSearchTerms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 版本标记识别与核心歌名剥离 */
class VersionMarkersTest {

    @Test
    fun `正标题中的 live 词不算版本标记`() {
        assertTrue(versionKindsOf("Live Forever").isEmpty())
        assertTrue(versionKindsOf("晴天").isEmpty())
    }

    @Test
    fun `括号、连接符与尾部紧贴的版本词都能识别`() {
        assertEquals(setOf(TrackVersionKind.LIVE), versionKindsOf("晴天 (Live)"))
        assertEquals(setOf(TrackVersionKind.REMIX), versionKindsOf("晴天 - Remix"))
        assertEquals(setOf(TrackVersionKind.REMIX), versionKindsOf("晴天Remix"))
        assertEquals(setOf(TrackVersionKind.DJ), versionKindsOf("晴天DJ版"))
    }

    @Test
    fun `核心歌名去掉版本后缀与翻唱前缀`() {
        assertEquals("晴天", coreTitleOf("晴天 (DJ版)"))
        assertEquals("晴天", coreTitleOf("晴天Remix"))
        assertEquals("晴天", coreTitleOf("晴天 - Live"))
        assertEquals("晴天", coreTitleOf("翻唱：晴天"))
        assertEquals("周杰伦 晴天", coreTitleOf("周杰伦 - 晴天"))
    }

    @Test
    fun `版本搜索词按类型归一`() {
        assertEquals(listOf("DJ版"), versionSearchTerms("晴天 (DJ版)"))
        assertEquals(listOf("Remix"), versionSearchTerms("晴天 - Remix"))
        assertEquals(listOf("Live"), versionSearchTerms("晴天 live版"))
        assertTrue(versionSearchTerms("晴天").isEmpty())
    }
}