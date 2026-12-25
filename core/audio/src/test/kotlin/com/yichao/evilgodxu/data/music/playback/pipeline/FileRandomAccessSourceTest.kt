package com.yichao.evilgodxu.data.music.playback.pipeline

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer

/** 本地文件随机读源：任意偏移前后跳读、越界与关闭语义 */
class FileRandomAccessSourceTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun fileOf(bytes: ByteArray): File {
        val file = temporaryFolder.newFile()
        file.writeBytes(bytes)
        return file
    }

    @Test
    fun `按绝对偏移前后跳读不改写源内容`() {
        val bytes = ByteArray(300) { (it % 251).toByte() }
        FileRandomAccessSource(fileOf(bytes)).use { source ->
            assertEquals(300L, source.size)

            val tail = ByteBuffer.allocate(40)
            assertEquals(40, source.read(260, tail, 40))
            assertArrayEquals(bytes.copyOfRange(260, 300), tail.array())

            // 往回读仍是原始字节，不受上一次读取位置影响
            val head = ByteBuffer.allocate(16)
            assertEquals(16, source.read(3, head, 16))
            assertArrayEquals(bytes.copyOfRange(3, 19), head.array())
        }
    }

    @Test
    fun `目标余量不足时只写余量且越界只读到末尾`() {
        val bytes = ByteArray(100) { it.toByte() }
        FileRandomAccessSource(fileOf(bytes)).use { source ->
            val small = ByteBuffer.allocate(8)
            assertEquals(8, source.read(10, small, 32))
            assertArrayEquals(bytes.copyOfRange(10, 18), small.array())

            val beyond = ByteBuffer.allocate(32)
            assertEquals(12, source.read(88, beyond, 32))
            beyond.flip()
            assertArrayEquals(bytes.copyOfRange(88, 100), ByteArray(12).also { beyond.get(it) })
        }
    }

    @Test
    fun `偏移在末尾或之后读不到字节`() {
        val source = FileRandomAccessSource(fileOf(ByteArray(16)))
        source.use {
            val target = ByteBuffer.allocate(8)
            assertEquals(0, it.read(16, target, 8))
            assertEquals(0, it.read(20, target, 8))
            assertEquals(0, target.position())
        }
    }
}