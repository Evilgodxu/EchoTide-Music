package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.AiffFixtures
import com.yichao.evilgodxu.core.data.library.isSupportedVideoFile
import com.yichao.evilgodxu.core.data.library.isSystemAudioFile
import com.yichao.evilgodxu.core.data.library.isUnsupportedAudioFile
import com.yichao.evilgodxu.core.data.library.readHeaderDurationMs
import com.yichao.evilgodxu.core.data.metadata.EmbeddedTagBackfill
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 扫描格式分流与未支持格式的定长头时长解析 */
class MusicScannerDiscoveryTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `系统音频与未支持格式按平台能力分流`() {
        assertTrue(isSystemAudioFile("/Music/song.mp3", "audio/mpeg"))
        assertTrue(isSystemAudioFile("/Music/song.flac", "audio/flac"))
        assertTrue(isSystemAudioFile("/Music/only-audio.mp4", "audio/mp4"))
        assertFalse(isSystemAudioFile("/Movies/clip.mp4", "video/mp4"))
        assertFalse(isSystemAudioFile("/Movies/clip.mp4", null))
        assertFalse(isSystemAudioFile("/Music/a.aiff", "audio/x-aiff"))
        assertFalse(isSystemAudioFile("/Music/a.aifc", "audio/x-aifc"))
        assertFalse(isSystemAudioFile("/Music/a.ape", "audio/x-ape"))

        assertTrue(isUnsupportedAudioFile("/Music/a.aif"))
        assertTrue(isUnsupportedAudioFile("/Music/a.aiff"))
        assertTrue(isUnsupportedAudioFile("/Music/a.aifc"))
        assertTrue(isUnsupportedAudioFile("/Music/a.ape"))
        assertTrue(isUnsupportedAudioFile("/Music/a.ALAC"))
        assertFalse(isUnsupportedAudioFile("/Movies/clip.mp4"))
        assertFalse(isUnsupportedAudioFile("/Music/song.mp3"))
        assertFalse(isUnsupportedAudioFile("/resource_packs/a.ape"))
    }

    @Test
    fun `视频只接受应用可解音轨的容器且排除资源目录`() {
        assertTrue(isSupportedVideoFile("/Movies/clip.mp4"))
        assertTrue(isSupportedVideoFile("/Movies/clip.MOV"))
        assertTrue(isSupportedVideoFile("/Movies/clip.webm"))
        assertTrue(isSupportedVideoFile("/Movies/clip.mkv"))
        assertFalse(isSupportedVideoFile("/Movies/clip.avi"))
        assertFalse(isSupportedVideoFile("/Music/song.mp3"))
        assertFalse(isSupportedVideoFile("/resource_packs/clip.mp4"))
    }

    @Test
    fun `视频 MP4 家族纳入内嵌标签回填容器`() {
        assertTrue(EmbeddedTagBackfill.isContainerPath("/Movies/clip.mp4"))
        assertTrue(EmbeddedTagBackfill.isContainerPath("/Movies/clip.MOV"))
        assertTrue(EmbeddedTagBackfill.isContainerPath("/Movies/clip.m4v"))
        assertTrue(EmbeddedTagBackfill.isContainerPath("/Movies/clip.3gp"))
        assertFalse(EmbeddedTagBackfill.isContainerPath("/Movies/clip.mkv"))
    }

    @Test
    fun `AIFF 与带 ID3 前缀的 APE 可从头解析时长`() {
        val aiff = File(temporaryFolder.root, "tone.aiff")
        aiff.writeBytes(
            AiffFixtures.aiff(
                AiffFixtures.commChunk(
                    channels = 2,
                    sampleFrames = 48_000,
                    sampleRate = 48_000,
                    bitsPerSample = 16,
                ),
            ),
        )
        assertEquals(1_000L, readHeaderDurationMs(aiff.path, aiff.length()))

        // ID3v2 标签大于首窗，APE 魔数需按标签长度跳转后才可见
        val id3PayloadSize = 5_000
        val id3Header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0,
            ((id3PayloadSize shr 21) and 0x7F).toByte(),
            ((id3PayloadSize shr 14) and 0x7F).toByte(),
            ((id3PayloadSize shr 7) and 0x7F).toByte(),
            (id3PayloadSize and 0x7F).toByte(),
        )
        val ape = File(temporaryFolder.root, "tagged.ape")
        ape.writeBytes(id3Header + ByteArray(id3PayloadSize) + apeBytes())
        val expectedMs = (1_536L * 1_000_000L / 44_100L) / 1_000L
        assertEquals(expectedMs, readHeaderDurationMs(ape.path, ape.length()))
    }

    @Test
    fun `损坏或过短的文件返回零时长`() {
        val broken = File(temporaryFolder.root, "broken.ape")
        broken.writeBytes(ByteArray(64) { 0x7F })
        assertEquals(0L, readHeaderDurationMs(broken.path, broken.length()))

        val tiny = File(temporaryFolder.root, "tiny.aiff")
        tiny.writeBytes(ByteArray(8))
        assertEquals(0L, readHeaderDurationMs(tiny.path, tiny.length()))
    }

    private fun apeBytes(): ByteArray {
        val bytes = ByteArray(84)
        "MAC ".toByteArray().copyInto(bytes, 0)
        putU16(bytes, 4, 3990)
        putU32(bytes, 8, 52)
        putU32(bytes, 12, 24)
        putU16(bytes, 52, 4000)
        putU32(bytes, 56, 1024)
        putU32(bytes, 60, 512)
        putU32(bytes, 64, 2)
        putU16(bytes, 68, 16)
        putU16(bytes, 70, 2)
        putU32(bytes, 72, 44_100)
        return bytes
    }

    private fun putU16(target: ByteArray, at: Int, value: Int) {
        target[at] = (value and 0xFF).toByte()
        target[at + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun putU32(target: ByteArray, at: Int, value: Int) {
        target[at] = (value and 0xFF).toByte()
        target[at + 1] = ((value ushr 8) and 0xFF).toByte()
        target[at + 2] = ((value ushr 16) and 0xFF).toByte()
        target[at + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}