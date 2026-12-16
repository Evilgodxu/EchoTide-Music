package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.utils.ignoreFailure
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer

/**
 * 在线音频的随机读源：基于 HTTP Range 请求按绝对偏移读取。
 *
 * 维持一条当前位置的流做顺序读取；请求偏移与当前位置不一致时关闭旧连接并按新偏移重新请求。
 * 总长度取自首个响应（206 的 Content-Range 或 200 的 Content-Length），拿不到长度的流不接管。
 * 服务器忽略 Range 返回 200 时自行丢弃前导字节；支持单线程访问。
 */
internal class HttpRandomAccessSource private constructor(
    private val url: String,
    private val connectTimeoutMs: Int,
    private val readTimeoutMs: Int,
    first: Opened,
) : RandomAccessSource {

    private class Opened(
        val connection: HttpURLConnection,
        val input: InputStream,
        val totalSize: Long,
    )

    private class Stream(
        val connection: HttpURLConnection,
        val input: InputStream,
        /** 本流下一条可读字节的绝对偏移 */
        var position: Long,
    )

    private var stream: Stream? = Stream(first.connection, first.input, 0L)
    private var closed = false
    private val scratch = ByteArray(SCRATCH_BYTES)

    override val size: Long = first.totalSize

    override fun read(offset: Long, target: ByteBuffer, length: Int): Int {
        require(offset >= 0) { "读取偏移不能为负：$offset" }
        require(length >= 0) { "读取长度不能为负：$length" }
        if (closed) throw IOException("在线源已关闭")
        if (length == 0 || target.remaining() <= 0) return 0
        if (offset >= size) return 0
        val limit = minOf(length.toLong(), size - offset, target.remaining().toLong()).toInt()
        val current = ensurePositioned(offset) ?: return 0
        val read = if (target.hasArray()) {
            readIntoArray(current, target, limit)
        } else {
            readIntoDirect(current, target, limit)
        }
        if (read > 0) current.position += read
        return read
    }

    override fun close() {
        if (closed) return
        closed = true
        closeStream()
    }

    private fun ensurePositioned(offset: Long): Stream? {
        val current = stream
        if (current != null && current.position == offset) return current
        closeStream()
        val opened = openStream(url, offset, connectTimeoutMs, readTimeoutMs) ?: return null
        return Stream(opened.connection, opened.input, offset).also { stream = it }
    }

    private fun readIntoArray(current: Stream, target: ByteBuffer, limit: Int): Int {
        val read = try {
            current.input.read(target.array(), target.arrayOffset() + target.position(), limit)
        } catch (e: IOException) {
            closeStream()
            throw e
        }
        if (read <= 0) return 0
        target.position(target.position() + read)
        return read
    }

    private fun readIntoDirect(current: Stream, target: ByteBuffer, limit: Int): Int {
        var total = 0
        while (total < limit) {
            val want = minOf(limit - total, scratch.size)
            val read = try {
                current.input.read(scratch, 0, want)
            } catch (e: IOException) {
                closeStream()
                throw e
            }
            if (read <= 0) break
            target.put(scratch, 0, read)
            total += read
            if (read < want) break
        }
        return total
    }

    private fun closeStream() {
        val current = stream
        stream = null
        if (current == null) return
        ignoreFailure { current.input.close() }
        ignoreFailure { current.connection.disconnect() }
    }

    internal companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 8_000
        const val DEFAULT_READ_TIMEOUT_MS = 8_000
        private const val SCRATCH_BYTES = 64 * 1024
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416

        /**
         * 打开在线读源：先按偏移 0 建连拿到总长度，后续读取按需重连。
         * 打不开、响应异常或长度未知时抛 [IOException]。
         */
        fun open(
            url: String,
            connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
            readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
        ): HttpRandomAccessSource {
            val first = openStream(url, 0L, connectTimeoutMs, readTimeoutMs)
                ?: throw IOException("在线源未给出长度：$url")
            return HttpRandomAccessSource(url, connectTimeoutMs, readTimeoutMs, first)
        }

        /** 按绝对偏移建一条流；偏移已到末尾（416）或忽略 Range 的响应提前结束时返回 null */
        private fun openStream(
            url: String,
            offset: Long,
            connectTimeoutMs: Int,
            readTimeoutMs: Int,
        ): Opened? {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Range", "bytes=$offset-")
            // 避免压缩传输让字节偏移对不上文件内容
            connection.setRequestProperty("Accept-Encoding", "identity")
            val code = try {
                connection.responseCode
            } catch (failure: Throwable) {
                ignoreFailure { connection.disconnect() }
                throw failure
            }
            when (code) {
                HttpURLConnection.HTTP_PARTIAL -> {
                    val total = parseContentRangeTotal(connection.getHeaderField("Content-Range"))
                    if (total == null || total <= 0L) {
                        ignoreFailure { connection.disconnect() }
                        throw IOException("Content-Range 非法：${connection.getHeaderField("Content-Range")}")
                    }
                    return Opened(connection, connection.inputStream, total)
                }

                HttpURLConnection.HTTP_OK -> {
                    val total = connection.contentLengthLong
                    if (total <= 0L) {
                        ignoreFailure { connection.disconnect() }
                        throw IOException("响应没有给出有效长度：$url")
                    }
                    val input = connection.inputStream
                    // 服务器忽略 Range：把前导字节读掉，等价于从 offset 开始
                    if (offset >= total || !skipFully(input, offset)) {
                        ignoreFailure { input.close() }
                        ignoreFailure { connection.disconnect() }
                        return null
                    }
                    return Opened(connection, input, total)
                }

                HTTP_RANGE_NOT_SATISFIABLE -> {
                    ignoreFailure { connection.disconnect() }
                    return null
                }

                else -> {
                    ignoreFailure { connection.disconnect() }
                    throw IOException("在线源响应异常：HTTP $code")
                }
            }
        }

        /** 从 `bytes start-end/total` 取总长度；总长度缺失（`*`）返回 null */
        internal fun parseContentRangeTotal(header: String?): Long? {
            if (header == null) return null
            val slash = header.lastIndexOf('/')
            if (slash <= 0 || slash + 1 >= header.length) return null
            return header.substring(slash + 1).trim().toLongOrNull()?.takeIf { it > 0L }
        }

        private fun skipFully(input: InputStream, count: Long): Boolean {
            var remaining = count
            val buffer = ByteArray(8 * 1024)
            while (remaining > 0) {
                val want = minOf(remaining, buffer.size.toLong()).toInt()
                val read = try {
                    input.read(buffer, 0, want)
                } catch (_: IOException) {
                    return false
                }
                if (read <= 0) return false
                remaining -= read
            }
            return true
        }
    }
}