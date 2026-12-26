package com.yichao.evilgodxu.feature.home

import com.yichao.evilgodxu.core.model.AudioOutputDevice
import com.yichao.evilgodxu.core.model.AudioSignalPathFormat
import com.yichao.evilgodxu.feature.home.component.player.formatDisplayLabel
import org.junit.Assert.assertEquals
import org.junit.Test

/** 音频信息条文案：格式、位深/采样率、比特率与输出设备标记 */
class FormatDisplayLabelTest {

    private val lossless = AudioSignalPathFormat(
        format = "FLAC",
        sampleRate = 96_000,
        outputRate = 96_000,
        bitDepth = 24,
        channels = 2,
        bitrate = 4_632,
    )

    private val empty = AudioSignalPathFormat(
        format = null,
        sampleRate = null,
        outputRate = null,
        bitDepth = null,
        channels = null,
        bitrate = null,
    )

    @Test
    fun `扬声器不追加设备标记`() {
        assertEquals("FLAC · 24bit/96kHz · 4632kbps", formatDisplayLabel(lossless, AudioOutputDevice.Speaker))
    }

    @Test
    fun `蓝牙追加 BT 标记`() {
        assertEquals(
            "FLAC · 24bit/96kHz · 4632kbps · BT",
            formatDisplayLabel(lossless, AudioOutputDevice.Bluetooth),
        )
    }

    @Test
    fun `独占追加 USB 标记`() {
        assertEquals(
            "FLAC · 24bit/96kHz · 4632kbps · USB",
            formatDisplayLabel(lossless, AudioOutputDevice.UsbExclusive),
        )
    }

    @Test
    fun `缺失格式项跳过，设备标记仍保留`() {
        assertEquals("USB", formatDisplayLabel(empty, AudioOutputDevice.UsbExclusive))
        assertEquals(null, formatDisplayLabel(empty, AudioOutputDevice.Speaker))
    }
}