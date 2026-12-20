package com.yichao.evilgodxu.data.settings

import org.junit.Assert.assertEquals
import org.junit.Test

// 默认值即首次安装的开关状态
class PlaybackSettingsTest {

    @Test
    fun `默认值锁定首次安装时的开关状态`() {
        val settings = PlaybackSettings()

        assertEquals(false, settings.miniPlayerEnabled)
        assertEquals(true, settings.wordByWordRendering)
        assertEquals(true, settings.swipeToChangeTrack)
        assertEquals(false, settings.backgroundFlow)
        assertEquals(false, settings.scanVideos)
        assertEquals(false, settings.usbExclusiveOutput)
        assertEquals(false, settings.volumeGain)
        assertEquals(false, settings.syncPlaybackEnabled)
    }

    @Test
    fun `全部键缺失时回落到默认值`() {
        val settings = playbackSettingsOf(
            miniPlayerEnabled = null,
            wordByWordRendering = null,
            swipeToChangeTrack = null,
            backgroundFlow = null,
            scanVideos = null,
            usbExclusiveOutput = null,
            volumeGain = null,
            syncPlaybackEnabled = null,
        )

        assertEquals(PlaybackSettings(), settings)
    }

    @Test
    fun `已落盘的值优先于默认值`() {
        val settings = playbackSettingsOf(
            miniPlayerEnabled = true,
            wordByWordRendering = false,
            swipeToChangeTrack = false,
            backgroundFlow = true,
            scanVideos = true,
            usbExclusiveOutput = false,
            volumeGain = true,
            syncPlaybackEnabled = true,
        )

        assertEquals(true, settings.miniPlayerEnabled)
        assertEquals(false, settings.wordByWordRendering)
        assertEquals(false, settings.swipeToChangeTrack)
        assertEquals(true, settings.backgroundFlow)
        assertEquals(true, settings.scanVideos)
        assertEquals(false, settings.usbExclusiveOutput)
        assertEquals(true, settings.volumeGain)
        assertEquals(true, settings.syncPlaybackEnabled)
    }

    @Test
    fun `部分键缺失时逐项回落而不影响其余键`() {
        val settings = playbackSettingsOf(
            miniPlayerEnabled = true,
            wordByWordRendering = null,
            swipeToChangeTrack = null,
            backgroundFlow = null,
            scanVideos = null,
            usbExclusiveOutput = true,
            volumeGain = null,
            syncPlaybackEnabled = null,
        )

        assertEquals(true, settings.miniPlayerEnabled)
        assertEquals(true, settings.wordByWordRendering)
        assertEquals(true, settings.swipeToChangeTrack)
        assertEquals(false, settings.backgroundFlow)
        assertEquals(false, settings.scanVideos)
        assertEquals(true, settings.usbExclusiveOutput)
        assertEquals(false, settings.volumeGain)
        assertEquals(false, settings.syncPlaybackEnabled)
    }
}
