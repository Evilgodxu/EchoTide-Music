package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** 本地条目键解析：普通路径、file URI、内容 URI 委托与在线地址分流 */
class LocalTrackSourcesTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun fileWith(bytes: ByteArray): File =
        temporaryFolder.newFile().also { it.writeBytes(bytes) }

    private fun readAll(source: RandomAccessSource): ByteArray {
        val buffer = ByteBuffer.allocate(source.size.toInt())
        val read = source.read(0, buffer, source.size.toInt())
        return buffer.array().copyOf(read)
    }

    @Test
    fun `普通路径直接打开本地文件`() {
        val bytes = byteArrayOf(1, 2, 3, 4, 5)
        val file = fileWith(bytes)
        val content = { _: String -> fail("不应走内容 URI"); null }
        LocalTrackSources.open(file.absolutePath, content).use { source ->
            assertEquals(5L, source.size)
            assertEquals(bytes.toList(), readAll(source).toList())
        }
    }

    @Test
    fun `file URI 支持转义与中文路径`() {
        val bytes = byteArrayOf(9, 8, 7)
        val file = File(temporaryFolder.root, "测试 音频.flac").also { it.writeBytes(bytes) }
        val key = file.toURI().toString()
        assertTrue(key.contains("%"))
        val content = { _: String -> fail("不应走内容 URI"); null }
        LocalTrackSources.open(key, content).use { source ->
            assertEquals(3L, source.size)
            assertEquals(bytes.toList(), readAll(source).toList())
        }
    }

    @Test
    fun `内容 URI 交给委托方打开`() {
        val fake = object : RandomAccessSource {
            override val size: Long = 1
            override fun read(offset: Long, target: ByteBuffer, length: Int): Int = 0
            override fun close() = Unit
        }
        var received: String? = null
        val opened = LocalTrackSources.open("content://media/external/audio/media/1") {
            received = it
            fake
        }
        assertSame(fake, opened)
        assertEquals("content://media/external/audio/media/1", received)
    }

    @Test
    fun `内容 URI 委托返回 null 时报错`() {
        try {
            LocalTrackSources.open("content://media/external/audio/media/1") { null }
            fail("应抛 IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("内容 URI"))
        }
    }

    @Test
    fun `在线地址不在本地解析范围内`() {
        assertTrue(LocalTrackSources.isOnline("http://example.com/a.mp3"))
        assertTrue(LocalTrackSources.isOnline("HTTPS://example.com/a.mp3"))
        assertFalse(LocalTrackSources.isOnline("/sdcard/a.mp3"))
        assertFalse(LocalTrackSources.isLocal("http://example.com/a.mp3"))
        assertTrue(LocalTrackSources.isLocal("content://x"))
        try {
            LocalTrackSources.open("https://example.com/a.mp3") { null }
            fail("应抛 IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("HTTP"))
        }
    }

    @Test
    fun `不存在的本地文件报错`() {
        val missing = File(temporaryFolder.root, "missing.flac").absolutePath
        try {
            LocalTrackSources.open(missing) { null }
            fail("应抛 IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("不存在"))
        }
    }

    @Test
    fun `file URI 路径解码`() {
        assertEquals("/sdcard/Music/a b.flac", LocalTrackSources.filePathOf("file:///sdcard/Music/a%20b.flac"))
        assertEquals("/sdcard/Music/游.flac", LocalTrackSources.filePathOf("file:///sdcard/Music/游.flac"))
        assertEquals("/tmp/x.mp3", LocalTrackSources.filePathOf("file:///tmp/x.mp3"))
    }
}