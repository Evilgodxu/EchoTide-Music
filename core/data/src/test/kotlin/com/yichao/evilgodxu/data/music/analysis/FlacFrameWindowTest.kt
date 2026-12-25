package com.yichao.evilgodxu.data.music.analysis

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// 窗口缓冲的分界行为：帧跨窗时必须续读，余量必须原地保留
class FlacFrameWindowTest {

    private fun stream(size: Int) = ByteArray(size) { (it % 251).toByte() }

    @Test
    fun `续读一次给多少收多少`() {
        val data = stream(300)
        val window = FlacFrameWindow(ByteArrayInputStream(data), initialBytes = 1024)
        assertTrue(window.refill(refillBytes = 128))
        // 底层一次 read 就交出全部 300 字节，窗口照收，不为凑整而截断
        assertEquals(300, window.available)
        assertEquals(data[0], window.buffer[0])
    }

    @Test
    fun `消费后余量留在头部`() {
        val data = stream(300)
        val window = FlacFrameWindow(ByteArrayInputStream(data), initialBytes = 1024)
        window.refill(refillBytes = 200)
        window.consume(150)
        assertEquals(150, window.available)
        // 余量应当仍是原始偏移 150 起的字节
        assertEquals(data[150], window.buffer[window.start])
    }

    @Test
    fun `窗口不够长时扩容继续读`() {
        val data = stream(512)
        val window = FlacFrameWindow(ByteArrayInputStream(data), initialBytes = 64, maxBytes = 1024)
        // 目标 256 超过初始窗口，必须靠扩容满足
        assertTrue(window.refill(refillBytes = 256))
        assertTrue("窗口应已扩容", window.buffer.size > 64)
        assertEquals(256, window.available)
    }

    @Test
    fun `到上限仍不够就不再扩`() {
        val data = stream(512)
        val window = FlacFrameWindow(ByteArrayInputStream(data), initialBytes = 64, maxBytes = 64)
        // 目标大于上限：读满即止，不会无限循环
        assertTrue(window.refill(refillBytes = 256))
        assertEquals(64, window.available)
        assertFalse(window.grow())
    }

    @Test
    fun `读空后不再有数据`() {
        val window = FlacFrameWindow(ByteArrayInputStream(stream(10)), initialBytes = 64)
        window.refill(refillBytes = 128)
        assertEquals(10, window.available)
        window.consume(10)
        assertTrue("已到文件尾", window.eof)
        assertFalse(window.refill(refillBytes = 128))
        assertEquals(0, window.available)
    }

    @Test
    fun `消费超过余量时只前进到末尾`() {
        val window = FlacFrameWindow(ByteArrayInputStream(stream(20)), initialBytes = 64)
        window.refill(refillBytes = 64)
        window.consume(999)
        assertEquals(0, window.available)
    }
}
