package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.utils.ignoreFailure
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 在线音频的随机读源：基于 HTTP Range 请求按绝对偏移读取。
 *
 * 读线程只从内存里的滑窗缓冲取数，网络下载由后台预取线程按窗口顺序灌入缓冲：
 * 解复用器逐帧的「先探帧头再回读整帧」不会打断连接，读线程也不必等网络往返，
 * 连续播放时一条连接顺序下到底，缓冲始终领先播放位置一段距离。
 * 请求偏移落在窗口之外（定位、回跳到已丢弃区域）时窗口重置到该偏移并让预取线程重新建连；
 * 服务器忽略 Range（首个响应为 200）时只能顺序读整条流，向前定位沿用现有连接丢弃中间字节，
 * 回跳才重新建连并丢弃前导。
 * 总长度取自首个响应（206 的 Content-Range 或 200 的 Content-Length），拿不到长度的流不接管，
 * 重建连接拿到的总长与首个响应不一致时按错误终止，避免内容变更后拼出错位数据。
 * 支持单线程读取，[close] 可跨线程调用。
 */
internal class HttpRandomAccessSource private constructor(
    private val url: String,
    private val connectTimeoutMs: Int,
    private val readTimeoutMs: Int,
    first: Opened,
    bufferCapacity: Int,
) : RandomAccessSource {

    private class Opened(
        val connection: HttpURLConnection,
        val input: InputStream,
        val totalSize: Long,
        /** 首个响应是否为 206；为 false 时服务器忽略 Range，后续只能顺序读 200 流 */
        val supportsRange: Boolean,
    )

    override val size: Long = first.totalSize

    private val lock = ReentrantLock()
    private val dataAvailable = lock.newCondition()
    private val buffer = ByteArray(bufferCapacity)
    /** 窗口满时保留在读进度之后的历史字节，供逐帧回读帧头免于重新建连 */
    private val backHoldBytes: Int = minOf(BACK_HOLD_BYTES, bufferCapacity / 2)

    /** 缓冲窗口首字节的绝对偏移 */
    private var windowStart = 0L
    /** 窗口内已下载的字节数，覆盖 [windowStart, windowStart + windowFill) */
    private var windowFill = 0
    /** 读线程已消费到的绝对结束偏移；窗口满时只丢弃它之前（再留出 backHold）的数据 */
    private var consumedUntil = 0L
    /** 读线程要求预取线程改换起点时递增，预取线程据此放弃旧连接 */
    private var generation = 0L
    /** 预取线程已确认当前位置之后没有更多数据 */
    private var exhausted = false
    private var closed = false
    private var failure: IOException? = null
    private var activeConnection: Opened? = first
    /** 首个响应是否为 206；为 false 时服务器忽略 Range，后续只能顺序读 200 流 */
    private val rangeSupported: Boolean = first.supportsRange

    private val worker: Thread = Thread({ fetchLoop(first) }, THREAD_NAME).apply {
        isDaemon = true
        start()
    }

    override fun read(offset: Long, target: ByteBuffer, length: Int): Int {
        require(offset >= 0) { "读取偏移不能为负：$offset" }
        require(length >= 0) { "读取长度不能为负：$length" }
        if (length == 0 || target.remaining() <= 0) return 0
        if (offset >= size) return 0
        val limit = minOf(length.toLong(), size - offset, target.remaining().toLong()).toInt()
        return lock.withLock { awaitBufferedLocked(offset, target, limit) }
    }

    override fun close() {
        val connection: Opened?
        lock.withLock {
            if (closed) return
            closed = true
            connection = activeConnection
            activeConnection = null
            dataAvailable.signalAll()
        }
        closeOpened(connection)
    }

    /** 等到 [offset, offset + limit) 有数据可读并拷进目标；允许短读 */
    private fun awaitBufferedLocked(offset: Long, target: ByteBuffer, limit: Int): Int {
        while (true) {
            if (closed) throw IOException("在线源已关闭")
            failure?.let { throw it }
            val filledEnd = windowStart + windowFill
            if (offset in windowStart until filledEnd) {
                val from = (offset - windowStart).toInt()
                val available = minOf(windowFill - from, limit)
                target.put(buffer, from, available)
                consumedUntil = maxOf(consumedUntil, offset + available)
                // 读进度推进后预取线程可以丢前缀腾出空间
                dataAvailable.signalAll()
                return available
            }
            if (offset >= filledEnd) {
                if (exhausted) return 0
                if (offset > filledEnd) {
                    // 跳读越过下载末端：窗口重置到目标偏移重新预取
                    repositionLocked(offset)
                } else if (windowFill >= buffer.size) {
                    // 窗口满且读进度正好追上下载末端：就地按回读保留量丢前缀腾空间，
                    // 窗口末端不变、连接继续追加，避免与预取线程抢跑时无谓重连
                    val keep = minOf(windowFill, backHoldBytes)
                    compactLocked(windowFill - keep)
                    continue
                }
                dataAvailable.await()
                continue
            }
            // 回跳超出窗口（已丢弃的历史区域）：窗口重置到目标偏移
            repositionLocked(offset)
        }
    }

    /** 窗口重置到 [offset]，并通知预取线程放弃旧连接、改从该处取数 */
    private fun repositionLocked(offset: Long) {
        windowStart = offset
        windowFill = 0
        consumedUntil = offset
        exhausted = false
        generation++
        dataAvailable.signalAll()
    }

    private fun compactLocked(drop: Int) {
        val keep = windowFill - drop
        System.arraycopy(buffer, drop, buffer, 0, keep)
        windowStart += drop
        windowFill = keep
        dataAvailable.signalAll()
    }

    private fun fetchLoop(first: Opened) {
        var connection: Opened? = first
        var openedGeneration = 0L
        // 当前连接下一条将读出的字节绝对偏移；连接建立于 openAt 时等于 openAt
        var connectionOffset = 0L
        val chunk = ByteArray(IO_CHUNK_BYTES)
        try {
            while (true) {
                var openAt = -1L
                // > 0 表示本次读到的数据要进入窗口（值为读起点的绝对偏移），-1 表示追赶丢弃
                var appendFrom = -1L
                var want = 0
                lock.withLock {
                    while (true) {
                        if (closed || failure != null) return
                        if (openedGeneration != generation) {
                            openedGeneration = generation
                            val appendOffset = windowStart + windowFill
                            // 不支持 Range 的 200 流只能向前读：窗口起点还在连接位置之后时保留连接，
                            // 交给下方追赶分支跳过中间字节；回跳或支持 Range 时重建连接
                            if (rangeSupported || connection == null || appendOffset < connectionOffset) {
                                closeOpened(connection)
                                connection = null
                                activeConnection = null
                            }
                        }
                        if (exhausted) {
                            dataAvailable.await()
                            continue
                        }
                        if (windowFill >= buffer.size) {
                            val drop = (consumedUntil - windowStart) - backHoldBytes
                            if (drop <= 0L) {
                                dataAvailable.await()
                                continue
                            }
                            compactLocked(minOf(drop, windowFill.toLong()).toInt())
                            continue
                        }
                        val appendOffset = windowStart + windowFill
                        if (appendOffset >= size) {
                            exhausted = true
                            dataAvailable.signalAll()
                            continue
                        }
                        if (connection != null && connectionOffset < appendOffset) {
                            // 追赶：丢弃连接已过、窗口起点之前的字节，不进入缓冲
                            appendFrom = -1L
                            want = minOf(appendOffset - connectionOffset, chunk.size.toLong()).toInt()
                            break
                        }
                        if (connection != null && connectionOffset > appendOffset) {
                            // 连接位置越过了窗口起点且无法回退，只能重连
                            closeOpened(connection)
                            connection = null
                            activeConnection = null
                        }
                        if (connection == null) openAt = appendOffset
                        val room = minOf((buffer.size - windowFill).toLong(), size - appendOffset).toInt()
                        appendFrom = appendOffset
                        want = minOf(room, chunk.size)
                        break
                    }
                }
                if (openAt >= 0L) {
                    val opened = try {
                        openStream(url, openAt, connectTimeoutMs, readTimeoutMs)
                    } catch (io: IOException) {
                        val stale = lock.withLock {
                            if (closed) return
                            if (generation != openedGeneration) {
                                true
                            } else {
                                failure = io
                                dataAvailable.signalAll()
                                false
                            }
                        }
                        if (stale) continue
                        return
                    }
                    if (opened == null) {
                        lock.withLock {
                            if (!closed && generation == openedGeneration) {
                                exhausted = true
                                dataAvailable.signalAll()
                            }
                        }
                        continue
                    }
                    if (opened.totalSize != size) {
                        // 重建连接拿到的总长与首个响应不一致：内容已变更，继续读会拼出错位数据
                        val current = lock.withLock {
                            if (closed) return
                            if (generation != openedGeneration) {
                                false
                            } else {
                                failure = IOException("在线源长度发生变化：$size -> ${opened.totalSize}")
                                dataAvailable.signalAll()
                                true
                            }
                        }
                        closeOpened(opened)
                        if (current) return
                        continue
                    }
                    val kept = lock.withLock {
                        if (closed || generation != openedGeneration) {
                            false
                        } else {
                            connection = opened
                            activeConnection = opened
                            true
                        }
                    }
                    if (!kept) {
                        closeOpened(opened)
                        continue
                    }
                    connectionOffset = openAt
                }
                val current = connection ?: continue
                val read = try {
                    current.input.read(chunk, 0, want)
                } catch (io: IOException) {
                    lock.withLock {
                        if (closed) return
                        if (generation != openedGeneration) {
                            closeOpened(current)
                            connection = null
                            activeConnection = null
                        } else {
                            failure = io
                            dataAvailable.signalAll()
                        }
                    }
                    continue
                }
                if (read > 0) connectionOffset += read
                lock.withLock {
                    if (closed) return
                    if (read < 0) {
                        // 响应在总长度之前结束：与旧行为一致按数据到此为止处理
                        if (generation == openedGeneration) {
                            exhausted = true
                            dataAvailable.signalAll()
                        } else {
                            closeOpened(current)
                            connection = null
                            activeConnection = null
                        }
                        return@withLock
                    }
                    if (generation != openedGeneration) {
                        // 读取期间窗口被重置：本次数据作废，连接去留交给下轮按新窗口决定
                        return@withLock
                    }
                    if (read > 0 && appendFrom >= 0L) {
                        // 读取期间读线程可能就地压缩过窗口：压缩保持窗口末端绝对偏移不变，
                        // 按当前窗口尾重新定位写入点，序号与衔接仍然正确
                        val tail = windowStart + windowFill
                        if (tail == appendFrom && windowFill + read <= buffer.size) {
                            System.arraycopy(chunk, 0, buffer, windowFill, read)
                            windowFill += read
                            dataAvailable.signalAll()
                        }
                    }
                }
            }
        } catch (failure: Throwable) {
            val error = failure as? IOException ?: IOException("在线读源预取异常", failure)
            recordFailure(error)
        } finally {
            val remaining = lock.withLock {
                connection.also {
                    connection = null
                    if (activeConnection === it) activeConnection = null
                }
            }
            closeOpened(remaining)
        }
    }

    private fun recordFailure(failure: IOException) {
        lock.withLock {
            if (closed) return
            if (this.failure == null) this.failure = failure
            dataAvailable.signalAll()
        }
    }

    private fun closeOpened(opened: Opened?) {
        if (opened == null) return
        ignoreFailure { opened.connection.disconnect() }
        ignoreFailure { opened.input.close() }
    }

    internal companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 8_000
        const val DEFAULT_READ_TIMEOUT_MS = 8_000
        const val DEFAULT_BUFFER_BYTES = 2 * 1024 * 1024
        private const val BACK_HOLD_BYTES = 256 * 1024
        private const val IO_CHUNK_BYTES = 32 * 1024
        private const val THREAD_NAME = "EchoTide:HttpSource"
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416

        /**
         * 打开在线读源：先按偏移 0 建连拿到总长度，后台线程随即顺序预取后续数据。
         * 打不开、响应异常或长度未知时抛 [IOException]。
         */
        fun open(
            url: String,
            connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
            readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
            bufferBytes: Int = DEFAULT_BUFFER_BYTES,
        ): HttpRandomAccessSource {
            require(bufferBytes >= 2) { "在线读源缓冲容量过小：$bufferBytes" }
            val first = openStream(url, 0L, connectTimeoutMs, readTimeoutMs)
                ?: throw IOException("在线源未给出长度：$url")
            return HttpRandomAccessSource(url, connectTimeoutMs, readTimeoutMs, first, bufferBytes)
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
                    return Opened(connection, connection.inputStream, total, supportsRange = true)
                }

                HttpURLConnection.HTTP_OK -> {
                    val total = connection.contentLengthLong
                    if (total <= 0L) {
                        ignoreFailure { connection.disconnect() }
                        throw IOException("响应没有给出有效长度：$url")
                    }
                    val input = connection.inputStream
                    // 服务器忽略 Range：把前导字节读掉，等价于从 offset 开始
                    val skipped = try {
                        offset < total && skipFully(input, offset)
                    } catch (io: IOException) {
                        ignoreFailure { input.close() }
                        ignoreFailure { connection.disconnect() }
                        throw io
                    }
                    if (!skipped) {
                        ignoreFailure { input.close() }
                        ignoreFailure { connection.disconnect() }
                        return null
                    }
                    return Opened(connection, input, total, supportsRange = false)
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

        /** 丢弃 [count] 字节；流提前结束返回 false，网络错误按 [IOException] 上抛 */
        private fun skipFully(input: InputStream, count: Long): Boolean {
            var remaining = count
            val buffer = ByteArray(8 * 1024)
            while (remaining > 0) {
                val want = minOf(remaining, buffer.size.toLong()).toInt()
                val read = input.read(buffer, 0, want)
                if (read <= 0) return false
                remaining -= read
            }
            return true
        }
    }
}