package com.yichao.evilgodxu.data.music.playback.container.mkv

import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import java.nio.ByteBuffer

/** Matroska/WebM（EBML）元素 ID：取值保留可变长度标记位，与 Media3 的写法一致 */
internal object MkvId {
    const val EBML = 0x1A45DFA3
    const val EBML_READ_VERSION = 0x42F7
    const val DOC_TYPE = 0x4282
    const val DOC_TYPE_READ_VERSION = 0x4285

    const val SEGMENT = 0x18538067
    const val SEEK_HEAD = 0x114D9B74
    const val INFO = 0x1549A966
    const val TIMECODE_SCALE = 0x2AD7B1
    const val DURATION = 0x4489

    const val TRACKS = 0x1654AE6B
    const val TRACK_ENTRY = 0xAE
    const val TRACK_NUMBER = 0xD7
    const val TRACK_TYPE = 0x83
    const val CODEC_ID = 0x86
    const val CODEC_PRIVATE = 0x63A2
    const val CODEC_DELAY = 0x56AA
    const val SEEK_PRE_ROLL = 0x56BB
    const val DEFAULT_DURATION = 0x23E383
    const val AUDIO = 0xE1
    const val SAMPLING_FREQUENCY = 0xB5
    const val CHANNELS = 0x9F
    const val BIT_DEPTH = 0x6264
    const val CONTENT_ENCODINGS = 0x6D80
    const val CONTENT_ENCODING = 0x6240
    const val CONTENT_COMPRESSION = 0x5034
    const val CONTENT_ENCRYPTION = 0x5035

    const val CLUSTER = 0x1F43B675
    const val TIMESTAMP = 0xE7
    const val SIMPLE_BLOCK = 0xA3
    const val BLOCK_GROUP = 0xA0
    const val BLOCK = 0xA1
    const val BLOCK_DURATION = 0x9B

    const val CUES = 0x1C53BB6B
    const val CUE_POINT = 0xBB
    const val CUE_TIME = 0xB3
    const val CUE_TRACK_POSITIONS = 0xB7
    const val CUE_TRACK = 0xF7
    const val CUE_CLUSTER_POSITION = 0xF1

    const val VOID = 0xEC
    const val CRC32 = 0xBF
    const val CHAPTERS = 0x1043A770
    const val ATTACHMENTS = 0x1941A469
    const val TAGS = 0x1254C367

    /** Segment 一级子元素：未知长度 Cluster 遇到这些 ID 即视为结束 */
    fun isLevel1(id: Int): Boolean = when (id) {
        EBML, SEEK_HEAD, INFO, CLUSTER, TRACKS, CUES, ATTACHMENTS, CHAPTERS, TAGS -> true
        else -> false
    }
}

/** 数据源上的一个 EBML 元素头；[size] 为 -1 表示未知长度 */
internal class EbmlHeader(
    val id: Int,
    val size: Long,
    val headerStart: Long,
    val contentStart: Long,
) {
    val isUnknownSize: Boolean get() = size < 0L

    val contentEnd: Long
        get() = if (isUnknownSize) Long.MAX_VALUE else contentStart + size
}

internal fun ebmlMalformed(message: String): Nothing =
    throw DemuxException.MalformedContainer(message)

/** 变长整数首字节决定总字节数（1..8）；首字节为 0 时非法返回 0 */
internal fun vintLength(firstByte: Int): Int {
    if (firstByte == 0) return 0
    var length = 1
    var mask = 0x80
    while ((firstByte and mask) == 0) {
        mask = mask ushr 1
        length++
    }
    return length
}

/** EBML 时间码换算：ticks × TimestampScale（纳秒）→ 微秒，向下取整，与 Media3 口径一致 */
internal fun scaleTicksToUs(ticks: Long, timecodeScaleNs: Long): Long = ticks * timecodeScaleNs / 1000L

/**
 * 面向随机源的前向缓冲读取器：顺序遍历 EBML 时按窗口预读，跳转只改逻辑位置，
 * 稳态读块头与载荷不分配临时对象。
 */
internal class EbmlSource(
    private val source: RandomAccessSource,
    private val windowSize: Int = DEFAULT_WINDOW_SIZE,
) {
    private val window = ByteArray(windowSize)
    private val windowBuffer = ByteBuffer.wrap(window)
    private var windowStart = 0L
    private var windowLength = 0

    var position: Long = 0L

    val size: Long get() = source.size

    private fun ensureWindow(need: Int): Boolean {
        if (windowLength > 0 && position >= windowStart && position + need <= windowStart + windowLength) {
            return true
        }
        val remaining = source.size - position
        if (remaining <= 0L || need > windowSize) return false
        val want = minOf(windowSize.toLong(), remaining).toInt()
        windowBuffer.clear()
        windowBuffer.limit(want)
        var filled = 0
        while (filled < want) {
            val read = source.read(position + filled, windowBuffer, want - filled)
            if (read <= 0) break
            filled += read
        }
        windowStart = position
        windowLength = filled
        return filled >= need
    }

    /** 读一个字节；到达源末尾返回 -1 */
    fun readByteOrEnd(): Int {
        if (!ensureWindow(1)) return -1
        val value = window[(position - windowStart).toInt()].toInt() and 0xFF
        position++
        return value
    }

    fun readByte(): Int {
        val value = readByteOrEnd()
        if (value < 0) ebmlMalformed("EBML 数据在偏移 $position 截断")
        return value
    }

    /** 读一个元素头；干净到达源末尾或尾部头被截断时返回 null，由调用方按流结束处理 */
    fun readHeader(): EbmlHeader? {
        if (position >= source.size) return null
        val headerStart = position
        val first = readByteOrEnd()
        if (first < 0) return null
        val idLength = vintLength(first)
        if (idLength == 0 || idLength > 4) {
            ebmlMalformed("EBML 元素 ID 非法：偏移 $headerStart 首字节 0x${first.toString(16)}")
        }
        var id = first
        repeat(idLength - 1) {
            val next = readByteOrEnd()
            if (next < 0) return null
            id = (id shl 8) or next
        }
        val sizeFirst = readByteOrEnd()
        if (sizeFirst < 0) return null
        val sizeLength = vintLength(sizeFirst)
        if (sizeLength == 0 || sizeLength > 8) {
            ebmlMalformed("EBML 元素长度非法：偏移 $headerStart 首字节 0x${sizeFirst.toString(16)}")
        }
        val markerMask = 0x80 ushr (sizeLength - 1)
        var sizeValue = (sizeFirst and markerMask.inv()).toLong()
        repeat(sizeLength - 1) {
            val next = readByteOrEnd()
            if (next < 0) return null
            sizeValue = (sizeValue shl 8) or next.toLong()
        }
        val allOnes = (1L shl (7 * sizeLength)) - 1L
        return EbmlHeader(
            id = id,
            size = if (sizeValue == allOnes) -1L else sizeValue,
            headerStart = headerStart,
            contentStart = position,
        )
    }

    /** 读去掉标记位的变长整数（块内轨号、lacing 长度等） */
    fun readVarint(stripMarker: Boolean): Long {
        val first = readByte()
        val length = vintLength(first)
        if (length == 0 || length > 8) ebmlMalformed("EBML 变长整数非法：首字节 0x${first.toString(16)}")
        val markerMask = 0x80 ushr (length - 1)
        var value = (if (stripMarker) first and markerMask.inv() else first).toLong()
        repeat(length - 1) {
            value = (value shl 8) or readByte().toLong()
        }
        return value
    }

    fun readUInt(length: Int): Long {
        if (length !in 0..8) ebmlMalformed("EBML 无符号整数长度非法：$length")
        var value = 0L
        repeat(length) {
            value = (value shl 8) or readByte().toLong()
        }
        return value
    }

    /** 顺序读满 [length] 字节到 [target]；源提前结束判损坏容器 */
    fun readInto(target: ByteBuffer, length: Int) {
        var done = 0
        while (done < length) {
            if (!ensureWindow(1)) {
                ebmlMalformed("数据源在偏移 $position 提前结束，仍缺 ${length - done} 字节")
            }
            val available = minOf((windowStart + windowLength - position).toInt(), length - done)
            target.put(window, (position - windowStart).toInt(), available)
            position += available
            done += available
        }
    }

    /** 按绝对偏移读取到 [target]，尽量不破坏当前扫描位置；窗口内命中时直接拷贝 */
    fun readIntoAt(offset: Long, target: ByteBuffer, length: Int) {
        if (length == 0) return
        if (windowLength > 0 && offset >= windowStart && offset + length <= windowStart + windowLength) {
            target.put(window, (offset - windowStart).toInt(), length)
            return
        }
        val saved = position
        position = offset
        readInto(target, length)
        position = saved
    }
}

/** 内存字节流上的 EBML 元素头：偏移均为缓冲区下标 */
internal class EbmlByteHeader(
    val id: Int,
    val contentStart: Int,
    val contentEnd: Int,
) {
    val size: Int get() = contentEnd - contentStart
}

/**
 * 解析 Info/Tracks/Cues 这类低频元数据用的小缓冲游标。
 * 元数据元素必须为已知长度且完整落在父元素范围内，越界即判损坏容器。
 */
internal class EbmlCursor(
    private val data: ByteArray,
    var position: Int = 0,
    private val limit: Int = data.size,
) {
    fun readHeader(): EbmlByteHeader {
        if (position >= limit) ebmlMalformed("EBML 元数据元素头截断")
        val first = data[position++].toInt() and 0xFF
        val idLength = vintLength(first)
        if (idLength == 0 || idLength > 4 || position + idLength - 1 > limit) {
            ebmlMalformed("EBML 元数据元素 ID 非法")
        }
        var id = first
        repeat(idLength - 1) {
            id = (id shl 8) or (data[position++].toInt() and 0xFF)
        }
        if (position >= limit) ebmlMalformed("EBML 元数据元素长度截断")
        val sizeFirst = data[position++].toInt() and 0xFF
        val sizeLength = vintLength(sizeFirst)
        if (sizeLength == 0 || sizeLength > 8 || position + sizeLength - 1 > limit) {
            ebmlMalformed("EBML 元数据元素长度非法")
        }
        val markerMask = 0x80 ushr (sizeLength - 1)
        var sizeValue = (sizeFirst and markerMask.inv()).toLong()
        repeat(sizeLength - 1) {
            sizeValue = (sizeValue shl 8) or (data[position++].toLong() and 0xFF)
        }
        val allOnes = (1L shl (7 * sizeLength)) - 1L
        if (sizeValue == allOnes) ebmlMalformed("元数据元素长度未知，无法解析")
        val contentStart = position
        val contentEnd = contentStart + sizeValue
        if (sizeValue > Int.MAX_VALUE || contentEnd > limit) {
            ebmlMalformed("EBML 元数据元素越过父级边界")
        }
        return EbmlByteHeader(id, contentStart, contentEnd.toInt())
    }

    fun readUInt(header: EbmlByteHeader): Long {
        val size = header.size
        if (size > 8) ebmlMalformed("EBML 无符号整数长度非法：$size")
        var value = 0L
        var at = header.contentStart
        repeat(size) {
            value = (value shl 8) or (data[at++].toLong() and 0xFF)
        }
        position = header.contentEnd
        return value
    }

    fun readFloat(header: EbmlByteHeader): Double {
        val value = when (header.size) {
            0 -> 0.0
            4 -> Float.fromBits(readInt(header.contentStart, 4)).toDouble()
            8 -> Double.fromBits(readLong(header.contentStart, 8))
            else -> ebmlMalformed("EBML 浮点长度非法：${header.size}")
        }
        position = header.contentEnd
        return value
    }

    fun readString(header: EbmlByteHeader): String {
        var trimmed = header.contentEnd
        while (trimmed > header.contentStart && data[trimmed - 1].toInt() == 0) trimmed--
        val text = String(data, header.contentStart, trimmed - header.contentStart, Charsets.UTF_8)
        position = header.contentEnd
        return text
    }

    fun readBinary(header: EbmlByteHeader): ByteArray {
        val bytes = data.copyOfRange(header.contentStart, header.contentEnd)
        position = header.contentEnd
        return bytes
    }

    private fun readInt(at: Int, size: Int): Int {
        var value = 0
        repeat(size) { value = (value shl 8) or (data[at + it].toInt() and 0xFF) }
        return value
    }

    private fun readLong(at: Int, size: Int): Long {
        var value = 0L
        repeat(size) { value = (value shl 8) or (data[at + it].toLong() and 0xFF) }
        return value
    }
}

internal const val DEFAULT_WINDOW_SIZE = 64 * 1024