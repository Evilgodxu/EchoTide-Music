package com.yichao.evilgodxu.data.music.analysis

import java.io.BufferedInputStream
import java.io.FileInputStream

/**
 * Ogg 页里的音频包流：跳过 [headerPackets] 个头部包，其后按包交给解码核。
 *
 * 频谱与响度分析只要 PCM，不需要 MediaExtractor 的逐包前进：
 * 真机上容器 advance() 约 40 µs/包，120 秒 Opus 光解复用就花 220 ms。
 * 这里按页读、按段拼包，跨页包靠 lacing 的 255 续段还原。
 * 只接受从文件头就是 OggS 的单条逻辑流；链式流与其它封装交回容器处理。
 */
internal class OggOpusStream(
    path: String,
    headerPackets: Int = SKIP_PACKETS,
    maxPacketBytes: Int = MAX_PACKET_BYTES,
) : AutoCloseable {

    private val input = BufferedInputStream(FileInputStream(path), IO_BUFFER_BYTES)
    private val header = ByteArray(PAGE_HEADER_BYTES)
    private val segments = ByteArray(MAX_SEGMENTS)
    private val page = ByteArray(MAX_PAGE_BYTES)
    private val packet = ByteArray(maxPacketBytes)

    private var segmentCount = 0
    private var segmentIndex = 0
    private var bodyOffset = 0
    private var packetLength = 0
    // 当前包是否跨到下一页；跳过的包也要跟踪，续页标记才对得上
    private var partial = false
    // 头部包不是音频，按构造参数跳过（Opus 是两个，Ogg FLAC 的映射头由调用方先读）
    private var skipPackets = headerPackets
    private var serial = -1
    private var finished = false

    /** 读下一个音频包写入 [out]，返回字节数；-1 表示流结束或数据损坏 */
    fun next(out: ByteArray): Int {
        while (true) {
            if (segmentIndex < segmentCount) {
                val length = segments[segmentIndex++].toInt() and 0xFF
                // 头部与标签包可能带封面，远大于包缓冲，跳过时不落任何拷贝
                val skipping = skipPackets > 0
                if (!skipping) {
                    if (packetLength + length > packet.size) return stop()
                    System.arraycopy(page, bodyOffset, packet, packetLength, length)
                    packetLength += length
                }
                bodyOffset += length
                partial = length == 255
                // 255 表示包续到下一段，小于 255 才是包尾
                if (partial) continue
                if (skipping) {
                    skipPackets--
                    continue
                }
                val size = packetLength
                packetLength = 0
                if (size > out.size) return stop()
                System.arraycopy(packet, 0, out, 0, size)
                return size
            }
            if (!readPage()) return stop()
        }
    }

    override fun close() = input.close()

    // 读一页；失败即整条流结束
    private fun readPage(): Boolean {
        if (finished) return false
        if (readFully(header, 0, PAGE_HEADER_BYTES) < PAGE_HEADER_BYTES) return false
        if (header[0] != 'O'.code.toByte() || header[1] != 'g'.code.toByte() ||
            header[2] != 'g'.code.toByte() || header[3] != 'S'.code.toByte()
        ) {
            return false
        }
        val pageSerial = intLE(header, 14)
        if (serial < 0) serial = pageSerial
        if (pageSerial != serial) return false
        val count = header[26].toInt() and 0xFF
        if (readFully(segments, 0, count) < count) return false
        var bodyLength = 0
        for (index in 0 until count) bodyLength += segments[index].toInt() and 0xFF
        if (bodyLength > page.size) return false
        if (readFully(page, 0, bodyLength) < bodyLength) return false
        // 续页标记必须与未完成的包一致，否则说明页序丢了
        if (count > 0) {
            val continued = (header[5].toInt() and CONTINUED_PAGE) != 0
            if (continued != partial) return false
        }
        segmentCount = count
        segmentIndex = 0
        bodyOffset = 0
        return true
    }

    // 读满指定长度；流尾返回已读字节数
    private fun readFully(target: ByteArray, offset: Int, length: Int): Int {
        var total = 0
        while (total < length) {
            val read = input.read(target, offset + total, length - total)
            if (read < 0) break
            total += read
        }
        return total
    }

    private fun stop(): Int {
        finished = true
        return -1
    }

    private fun intLE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private companion object {
        const val IO_BUFFER_BYTES = 64 * 1024
        const val PAGE_HEADER_BYTES = 27
        const val MAX_SEGMENTS = 255
        // 段值最大 255，一页净荷上限 255 × 255
        const val MAX_PAGE_BYTES = 255 * 255
        // Opus 单包上限 1275 字节，跨页拼接也远小于这个容量
        const val MAX_PACKET_BYTES = 8 * 1024
        const val SKIP_PACKETS = 2
        const val CONTINUED_PAGE = 0x01
    }
}
