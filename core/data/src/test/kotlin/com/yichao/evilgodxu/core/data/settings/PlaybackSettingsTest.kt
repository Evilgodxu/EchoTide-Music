package com.yichao.evilgodxu.core.data.settings

import androidx.datastore.preferences.core.mutablePreferencesOf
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
        assertEquals(false, settings.autoTransition)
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
            autoTransition = true,
        )

        assertEquals(true, settings.miniPlayerEnabled)
        assertEquals(false, settings.wordByWordRendering)
        assertEquals(false, settings.swipeToChangeTrack)
        assertEquals(true, settings.backgroundFlow)
        assertEquals(true, settings.scanVideos)
        assertEquals(false, settings.usbExclusiveOutput)
        assertEquals(true, settings.volumeGain)
        assertEquals(true, settings.autoTransition)
    }

    @Test
    fun `自动混音开关写入后从播放设置读回一致`() {
        val prefs = mutablePreferencesOf()

        prefs.applyPlaybackSettings { it.copy(autoTransition = true) }
        assertEquals(true, prefs.toPlaybackSettings().autoTransition)

        prefs.applyPlaybackSettings { it.copy(autoTransition = false) }
        assertEquals(false, prefs.toPlaybackSettings().autoTransition)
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
        )

        assertEquals(true, settings.miniPlayerEnabled)
        assertEquals(true, settings.wordByWordRendering)
        assertEquals(true, settings.swipeToChangeTrack)
        assertEquals(false, settings.backgroundFlow)
        assertEquals(false, settings.scanVideos)
        assertEquals(true, settings.usbExclusiveOutput)
        assertEquals(false, settings.volumeGain)
            }
}