package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.MemorySource
import com.yichao.evilgodxu.core.audio.pipeline.probeAudioTrack
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 扫描期音轨探测：有音轨容器可入列，无音轨视频与非法数据被剔除 */
class AudioTrackProbeTest {

    @Test
    fun `有音轨的容器返回真且探测后关闭数据源`() {
        val bytes = File("src/test/resources/audio/sample.m4a").readBytes()
        val source = MemorySource(bytes)
        assertTrue(probeAudioTrack(source))
        assertTrue(source.closed)
    }

    @Test
    fun `无音轨的 MP4 与非法数据返回假`() {
        // 仅含 ftyp 的视频容器头，没有音频轨
        val ftypOnly = byteArrayOf(
            0, 0, 0, 24,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0, 0, 0, 0,
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '1'.code.toByte(),
        )
        val videoSource = MemorySource(ftypOnly)
        assertFalse(probeAudioTrack(videoSource))
        assertTrue(videoSource.closed)

        val garbage = MemorySource(ByteArray(64) { 0x7F })
        assertFalse(probeAudioTrack(garbage))
        assertTrue(garbage.closed)
    }
}