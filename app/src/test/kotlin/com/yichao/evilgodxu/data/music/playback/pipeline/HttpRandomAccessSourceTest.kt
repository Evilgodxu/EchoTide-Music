package com.yichao.evilgodxu.data.music.playback.pipeline

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.ByteBuffer

/** 在线读源：HTTP Range 随机读、忽略 Range 的回退、长度解析与异常响应 */
class HttpRandomAccessSourceTest {

    private var server: HttpServer? = null

    @After
    fun tearDown() {
        server?.stop(0)
    }

    private fun payload(size: Int = 100): ByteArray = ByteArray(size) { (it % 251).toByte() }

    private fun startServer(
        bytes: ByteArray = payload(),
        supportRange: Boolean = true,
        status: Int = 200,
        withLength: Boolean = true,
    ): String {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/audio") { exchange -> handle(exchange, bytes, supportRange, status, withLength) }
        http.start()
        server = http
        return "http://127.0.0.1:${http.address.port}/audio"
    }

    private fun handle(
        exchange: HttpExchange,
        bytes: ByteArray,
        supportRange: Boolean,
        status: Int,
        withLength: Boolean,
    ) {
        try {
            if (status != 200) {
                exchange.sendResponseHeaders(status, -1)
                exchange.close()
                return
            }
            val range = exchange.requestHeaders.getFirst("Range")
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            if (!withLength) {
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { it.write(bytes) }
                return
            }
            if (supportRange && range != null) {
                val start = Regex("bytes=(\\d+)-").find(range)?.groupValues?.get(1)?.toIntOrNull()
                if (start == null) {
                    exchange.sendResponseHeaders(416, -1)
                    exchange.close()
                    return
                }
                if (start >= bytes.size) {
                    exchange.sendResponseHeaders(416, -1)
                    exchange.close()
                    return
                }
                val slice = bytes.copyOfRange(start, bytes.size)
                exchange.responseHeaders.add("Content-Range", "bytes $start-${bytes.size - 1}/${bytes.size}")
                exchange.sendResponseHeaders(206, slice.size.toLong())
                exchange.responseBody.use { it.write(slice) }
            } else {
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        } catch (_: IOException) {
            exchange.close()
        }
    }

    private fun readFully(source: HttpRandomAccessSource, offset: Long, length: Int): ByteArray {
        val buffer = ByteBuffer.allocate(length)
        var read = 0
        while (read < length) {
            val n = source.read(offset + read, buffer, length - read)
            if (n <= 0) break
            read += n
        }
        return buffer.array().copyOf(read)
    }

    @Test
    fun `Content-Range 总长度解析`() {
        assertEquals(100L, HttpRandomAccessSource.parseContentRangeTotal("bytes 0-99/100"))
        assertEquals(4_000_000L, HttpRandomAccessSource.parseContentRangeTotal("bytes 100-199/4000000"))
        assertNull(HttpRandomAccessSource.parseContentRangeTotal("bytes 0-99/*"))
        assertNull(HttpRandomAccessSource.parseContentRangeTotal(null))
        assertNull(HttpRandomAccessSource.parseContentRangeTotal("bytes 0-99/"))
        assertNull(HttpRandomAccessSource.parseContentRangeTotal("garbage"))
    }

    @Test
    fun `支持 Range 时按绝对偏移前后跳读`() {
        val bytes = payload()
        val url = startServer(bytes)
        val source = HttpRandomAccessSource.open(url, 2_000, 2_000)
        try {
            assertEquals(bytes.size.toLong(), source.size)

            assertArrayEquals(bytes.copyOfRange(0, 30), readFully(source, 0, 30))
            assertArrayEquals(bytes.copyOfRange(70, 100), readFully(source, 70, 30))
            assertArrayEquals(bytes.copyOfRange(12, 40), readFully(source, 12, 28))
            assertArrayEquals(ByteArray(0), readFully(source, 100, 10))
            assertArrayEquals(bytes.copyOfRange(95, 100), readFully(source, 95, 20))
        } finally {
            source.close()
        }
    }

    @Test
    fun `支持 Range 时直写缓冲同样正确`() {
        val bytes = payload()
        val url = startServer(bytes)
        val source = HttpRandomAccessSource.open(url, 2_000, 2_000)
        try {
            val direct = ByteBuffer.allocateDirect(20)
            assertEquals(20, source.read(50, direct, 20))
            direct.flip()
            val actual = ByteArray(20)
            direct.get(actual)
            assertArrayEquals(bytes.copyOfRange(50, 70), actual)
        } finally {
            source.close()
        }
    }

    @Test
    fun `服务器忽略 Range 返回 200 时丢弃前导字节`() {
        val bytes = payload()
        val url = startServer(bytes, supportRange = false)
        val source = HttpRandomAccessSource.open(url, 2_000, 2_000)
        try {
            assertEquals(bytes.size.toLong(), source.size)
            assertArrayEquals(bytes.copyOfRange(0, 16), readFully(source, 0, 16))
            assertArrayEquals(bytes.copyOfRange(60, 90), readFully(source, 60, 30))
            assertArrayEquals(bytes.copyOfRange(5, 21), readFully(source, 5, 16))
        } finally {
            source.close()
        }
    }

    @Test
    fun `长度未知的响应打开失败`() {
        val url = startServer(withLength = false)
        try {
            HttpRandomAccessSource.open(url, 2_000, 2_000)
            fail("应因长度未知失败")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("长度"))
        }
    }

    @Test
    fun `404 响应打开失败`() {
        val url = startServer(status = 404)
        try {
            HttpRandomAccessSource.open(url, 2_000, 2_000)
            fail("应因响应异常失败")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("404"))
        }
    }

    @Test
    fun `关闭后再读抛异常且可重复关闭`() {
        val url = startServer()
        val source = HttpRandomAccessSource.open(url, 2_000, 2_000)
        source.close()
        source.close()
        try {
            source.read(0, ByteBuffer.allocate(4), 4)
            fail("关闭后读取应失败")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("关闭"))
        }
    }
}