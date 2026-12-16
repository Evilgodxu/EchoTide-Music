package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.utils.ignoreFailure
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * 本地文件的随机读源：按绝对偏移直接读文件通道，不维护读指针，可任意前后跳读。
 * 与解复用器同样假定单线程访问；[close] 关闭文件通道后不得再读。
 */
internal class FileRandomAccessSource(
    private val channel: FileChannel,
    override val size: Long = channel.size(),
) : RandomAccessSource {

    constructor(file: File) : this(FileChannel.open(file.toPath(), StandardOpenOption.READ))

    override fun read(offset: Long, target: ByteBuffer, length: Int): Int {
        require(offset >= 0) { "读取偏移不能为负：$offset" }
        require(length >= 0) { "读取长度不能为负：$length" }
        if (length == 0 || target.remaining() <= 0) return 0
        if (offset >= size) return 0
        val limit = minOf(length.toLong(), size - offset, target.remaining().toLong()).toInt()
        val slice = target.duplicate()
        slice.limit(slice.position() + limit)
        val read = channel.read(slice, offset)
        if (read > 0) target.position(target.position() + read)
        return read.coerceAtLeast(0)
    }

    override fun close() {
        ignoreFailure { channel.close() }
    }
}