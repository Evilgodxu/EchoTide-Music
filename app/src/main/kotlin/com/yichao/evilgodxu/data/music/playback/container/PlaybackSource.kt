package com.yichao.evilgodxu.data.music.playback.container

import java.nio.ByteBuffer

/**
 * 随机读取的字节源：容器探测、解析与定位只通过偏移访问，不关心数据来自文件还是在线流。
 *
 * 约定 [size] 为已知总长度；[read] 从 [offset] 起最多向 [target] 当前位置写 [length] 字节，
 * 返回实际读取字节数并推进 [target] 位置。实现允许短读，由 [readFully] 补足。
 */
internal interface RandomAccessSource : AutoCloseable {
    val size: Long

    fun read(offset: Long, target: ByteBuffer, length: Int): Int

    override fun close() = Unit
}

/** 读满指定字节；源提前结束时抛出损坏容器异常，避免截断文件被当成正常数据 */
internal fun RandomAccessSource.readFully(offset: Long, target: ByteBuffer, length: Int) {
    require(offset >= 0) { "读取偏移不能为负：$offset" }
    require(length >= 0) { "读取长度不能为负：$length" }
    require(length <= target.remaining()) { "目标缓冲余量 ${target.remaining()} 小于读取长度 $length" }
    var completed = 0
    while (completed < length) {
        val read = read(offset + completed, target, length - completed)
        if (read <= 0) {
            throw DemuxException.MalformedContainer(
                "数据源在偏移 ${offset + completed} 提前结束，仍缺 ${length - completed} 字节",
            )
        }
        completed += read
    }
}

/** 读一段连续字节，仅用于容器头等低频解析路径；热路径直接写入调用方缓冲 */
internal fun RandomAccessSource.readBytes(offset: Long, length: Int): ByteArray {
    require(length >= 0) { "读取长度不能为负：$length" }
    val bytes = ByteArray(length)
    if (length == 0) return bytes
    readFully(offset, ByteBuffer.wrap(bytes), length)
    return bytes
}

/** 容器头与块表字段读取：WAV 用小端，AIFF 用大端 */
internal object ContainerBytes {

    fun matches(bytes: ByteArray, at: Int, text: String): Boolean {
        if (at < 0 || at + text.length > bytes.size) return false
        for (index in text.indices) {
            if (bytes[at + index].toInt() and 0xFF != text[index].code) return false
        }
        return true
    }

    fun ascii(bytes: ByteArray, at: Int, length: Int): String {
        if (at < 0 || length < 0 || at + length > bytes.size) return ""
        return String(bytes, at, length, Charsets.ISO_8859_1)
    }

    fun u16le(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or
            ((bytes[at + 1].toInt() and 0xFF) shl 8)

    fun u32le(bytes: ByteArray, at: Int): Long =
        (bytes[at].toLong() and 0xFF) or
            ((bytes[at + 1].toLong() and 0xFF) shl 8) or
            ((bytes[at + 2].toLong() and 0xFF) shl 16) or
            ((bytes[at + 3].toLong() and 0xFF) shl 24)

    fun u16be(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xFF) shl 8) or
            (bytes[at + 1].toInt() and 0xFF)

    fun u32be(bytes: ByteArray, at: Int): Long =
        ((bytes[at].toLong() and 0xFF) shl 24) or
            ((bytes[at + 1].toLong() and 0xFF) shl 16) or
            ((bytes[at + 2].toLong() and 0xFF) shl 8) or
            (bytes[at + 3].toLong() and 0xFF)
}
