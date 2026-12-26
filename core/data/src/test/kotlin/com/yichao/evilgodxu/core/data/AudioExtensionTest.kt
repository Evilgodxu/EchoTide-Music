package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.download.audioExtensionOf
import org.junit.Assert.assertEquals
import org.junit.Test

/** 外部打开音频的扩展名推断：决定缓存文件名，也参与曲库同名同格式匹配 */
class AudioExtensionTest {

    @Test
    fun `显示名扩展名优先于 MIME`() {
        assertEquals("flac", audioExtensionOf("晴天.flac", "audio/mpeg", "12345"))
    }

    @Test
    fun `显示名缺失时按 MIME 推断`() {
        assertEquals("opus", audioExtensionOf(null, "audio/opus", "12345"))
    }

    @Test
    fun `扩展名大小写不敏感`() {
        assertEquals("m4a", audioExtensionOf("晴天.M4A", null, null))
    }

    @Test
    fun `无法识别时按 mp3 计`() {
        assertEquals("mp3", audioExtensionOf(null, "application/octet-stream", "12345"))
    }

    @Test
    fun `路径段带扩展名时也能识别`() {
        assertEquals("aiff", audioExtensionOf(null, null, "primary:Music/晴天.aiff"))
    }
}