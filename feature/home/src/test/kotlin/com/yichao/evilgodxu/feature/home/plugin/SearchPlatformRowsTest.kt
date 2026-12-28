package com.yichao.evilgodxu.feature.home.plugin

import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.OnlinePlatformOption
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchPlatformRowsTest {

    @Test
    fun `搜索平台菜单保留内置平台并追加自定义平台`() {
        val rows = searchPlatformRows(
            listOf(
                OnlinePlatformOption(MusicSearchSource.NETEASE, "网易云"),
                OnlinePlatformOption(MusicSearchSource.QQ, "QQ 音乐"),
                OnlinePlatformOption(MusicSearchSource("cc"), "歌词猫"),
            ),
        )
        assertEquals(listOf("wy", "qq", "cc"), rows.map { it["key"] })
        assertEquals(listOf("网易云", "QQ 音乐", "歌词猫"), rows.map { it["name"] })
        assertEquals(listOf("内置平台", "内置平台", "自定义音源"), rows.map { it["detail"] })
        assertEquals(listOf(false, false, true), rows.map { it["isCustom"] })
    }

    @Test
    fun `输出规格沿用原始规格的紧凑写法`() {
        assertEquals("PCM 24bit 44.1kHz", compactAudioSpecLabel("pcm", 24, 44100))
        assertEquals("FLAC 16bit 48.0kHz", compactAudioSpecLabel("FLAC", 16, 48000))
        assertEquals("PCM float32 44.1kHz", compactAudioSpecLabel("PCM", 32, 44100, isFloat = true))
    }
}