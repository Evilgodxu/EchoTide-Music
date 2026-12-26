package com.yichao.evilgodxu.feature.home

import com.yichao.evilgodxu.core.audio.stream.AudioStreamSpec
import com.yichao.evilgodxu.core.model.AudioSignalPathFormat
import com.yichao.evilgodxu.feature.home.component.player.audioStreamLabel
import com.yichao.evilgodxu.feature.home.component.player.toStreamSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 音频信息面板的流规格文案 */
class AudioStreamLabelTest {

    @Test
    fun `浮点解码写作 float 加位宽`() {
        val spec = AudioStreamSpec(codec = "PCM", sampleRate = 44_100, bitWidth = 32, isFloat = true, channels = 2)
        assertEquals("PCM · 44.1 kHz · float32 · 2 ch", audioStreamLabel(spec))
    }

    @Test
    fun `整型位深带 bit 单位`() {
        val spec = AudioStreamSpec(codec = "PCM", sampleRate = 44_100, bitWidth = 16, isFloat = false, channels = 2)
        assertEquals("PCM · 44.1 kHz · 16 bit · 2 ch", audioStreamLabel(spec))
    }

    @Test
    fun `缺失位深时只留编码 采样率与声道`() {
        val spec = AudioStreamSpec(codec = "MP3", sampleRate = 48_000, bitWidth = null, isFloat = false, channels = 2)
        assertEquals("MP3 · 48 kHz · 2 ch", audioStreamLabel(spec))
    }

    @Test
    fun `无可用字段时不给文案`() {
        val spec = AudioStreamSpec(codec = " ", sampleRate = null, bitWidth = null, isFloat = false, channels = null)
        assertNull(audioStreamLabel(spec))
    }

    @Test
    fun `源格式转成与解码输出同口径`() {
        val format = AudioSignalPathFormat(
            format = "FLAC",
            sampleRate = 96_000,
            outputRate = 96_000,
            bitDepth = 24,
            channels = 2,
            bitrate = 4_632,
        )
        val spec = format.toStreamSpec()
        assertEquals("FLAC", spec.codec)
        assertEquals(96_000, spec.sampleRate)
        assertEquals(24, spec.bitWidth)
        assertEquals(2, spec.channels)
    }
}