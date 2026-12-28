package com.yichao.evilgodxu.feature.home.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UiParamLongTest {
    @Test
    fun `超 53 位位数的歌单与曲目 ID 往返不丢低位`() {
        val base = 1_767_000_000_000L shl 20
        for (counter in 1L..8L) {
            val id = base or counter
            val fromLong = uiParamLong(mapOf("playlistId" to id), "playlistId")
            val fromString = uiParamLong(mapOf("playlistId" to id.toString()), "playlistId")
            assertEquals(id, fromLong)
            assertEquals(id, fromString)
            org.junit.Assert.assertNotEquals(id, id.toDouble().toLong())
        }
    }

    @Test
    fun `小整数与非法值解析边界`() {
        assertEquals(42L, uiParamLong(mapOf("trackId" to 42), "trackId"))
        assertEquals(42L, uiParamLong(mapOf("trackId" to "42"), "trackId"))
        assertNull(uiParamLong(mapOf("trackId" to "abc"), "trackId"))
        assertNull(uiParamLong(emptyMap(), "trackId"))
    }
}
