package com.yichao.evilgodxu.data.music.playback.container.mp4

import com.yichao.evilgodxu.data.music.playback.container.DemuxException

/** ISO BMFF box 类型码与解析辅助 */
internal object Mp4Type {
    val ftyp = typeOf("ftyp")
    val moov = typeOf("moov")
    val mdat = typeOf("mdat")
    val free = typeOf("free")
    val moof = typeOf("moof")
    val mvex = typeOf("mvex")
    val mfhd = typeOf("mfhd")
    val traf = typeOf("traf")
    val tfhd = typeOf("tfhd")
    val tfdt = typeOf("tfdt")
    val trun = typeOf("trun")
    val trex = typeOf("trex")
    val mehd = typeOf("mehd")
    val sidx = typeOf("sidx")
    val styp = typeOf("styp")
    val senc = typeOf("senc")
    val saiz = typeOf("saiz")
    val trak = typeOf("trak")
    val tkhd = typeOf("tkhd")
    val mvhd = typeOf("mvhd")
    val mdia = typeOf("mdia")
    val mdhd = typeOf("mdhd")
    val hdlr = typeOf("hdlr")
    val minf = typeOf("minf")
    val stbl = typeOf("stbl")
    val stsd = typeOf("stsd")
    val stts = typeOf("stts")
    val ctts = typeOf("ctts")
    val stsc = typeOf("stsc")
    val stsz = typeOf("stsz")
    val stz2 = typeOf("stz2")
    val stco = typeOf("stco")
    val co64 = typeOf("co64")
    val stss = typeOf("stss")
    val edts = typeOf("edts")
    val elst = typeOf("elst")
    val mp4a = typeOf("mp4a")
    val alac = typeOf("alac")
    val esds = typeOf("esds")
    val sinf = typeOf("sinf")
    val soun = typeOf("soun")

    private fun typeOf(text: String): Int {
        var value = 0
        for (character in text) {
            value = (value shl 8) or character.code
        }
        return value
    }
}

/** moov 内某个 box 的绝对字节区间 */
internal data class Mp4Box(
    val type: Int,
    val start: Int,
    val headerSize: Int,
    val size: Int,
) {
    val payloadStart: Int get() = start + headerSize
    val end: Int get() = start + size
}

/** top-level box 在随机源中的位置与大小 */
internal data class Mp4SourceBox(
    val type: Int,
    val start: Long,
    val headerSize: Int,
    val size: Long,
) {
    val payloadStart: Long get() = start + headerSize
    val end: Long get() = start + size
}

/** 大端字节游标，越界统一抛容器损坏 */
internal class Mp4Cursor(
    private val data: ByteArray,
    var position: Int,
    val limit: Int,
) {
    val remaining: Int get() = limit - position

    fun seek(offset: Int) {
        if (offset < 0 || offset > limit) malformed("box 偏移越界：$offset")
        position = offset
    }

    fun skip(count: Int) {
        requireRemaining(count)
        position += count
    }

    fun u8(): Int {
        requireRemaining(1)
        return data[position++].toInt() and 0xFF
    }

    fun u16(): Int {
        requireRemaining(2)
        val value = ((data[position].toInt() and 0xFF) shl 8) or
            (data[position + 1].toInt() and 0xFF)
        position += 2
        return value
    }

    fun i16(): Int = u16().toShort().toInt()

    fun u24(): Int {
        requireRemaining(3)
        val value = ((data[position].toInt() and 0xFF) shl 16) or
            ((data[position + 1].toInt() and 0xFF) shl 8) or
            (data[position + 2].toInt() and 0xFF)
        position += 3
        return value
    }

    fun u32(): Long {
        requireRemaining(4)
        val value = ((data[position].toLong() and 0xFF) shl 24) or
            ((data[position + 1].toLong() and 0xFF) shl 16) or
            ((data[position + 2].toLong() and 0xFF) shl 8) or
            (data[position + 3].toLong() and 0xFF)
        position += 4
        return value
    }

    fun i32(): Int = u32().toInt()

    fun u64(): Long {
        requireRemaining(8)
        var value = 0L
        for (index in 0 until 8) {
            val byte = data[position + index].toLong() and 0xFF
            if (index == 0 && byte >= 0x80) malformed("64 位字段超出 Long 范围")
            value = (value shl 8) or byte
        }
        position += 8
        return value
    }

    fun i64(): Long {
        requireRemaining(8)
        var value = 0L
        for (index in 0 until 8) {
            value = (value shl 8) or (data[position + index].toLong() and 0xFF)
        }
        position += 8
        return value
    }

    fun readBytes(count: Int): ByteArray {
        requireRemaining(count)
        val out = data.copyOfRange(position, position + count)
        position += count
        return out
    }

    /** 预读接下来 [count] 字节是否全为 0xFF，用于识别未知时长 */
    fun isNextAllOnes(count: Int): Boolean {
        requireRemaining(count)
        for (index in 0 until count) {
            if ((data[position + index].toInt() and 0xFF) != 0xFF) return false
        }
        return true
    }

    private fun requireRemaining(count: Int) {
        if (count < 0 || remaining < count) {
            malformed("box 数据越过末尾：需要 $count，剩余 $remaining")
        }
    }

    private fun malformed(message: String): Nothing =
        throw DemuxException.MalformedContainer(message)
}

/** 读取 [offset, limit) 内的一个 box 头 */
internal fun readBox(data: ByteArray, offset: Int, limit: Int): Mp4Box {
    if (limit - offset < 8) malformedBox("box 头越过末尾：偏移 $offset")
    val cursor = Mp4Cursor(data, offset, limit)
    val size32 = cursor.u32()
    val type = cursor.u32().toInt()
    var headerSize = 8
    var size: Long = size32
    if (size32 == 1L) {
        if (limit - offset < 16) malformedBox("largesize box 头越过末尾：偏移 $offset")
        size = cursor.u64()
        headerSize = 16
    } else if (size32 == 0L) {
        size = (limit - offset).toLong()
    }
    if (size < headerSize.toLong() || size > (limit - offset).toLong() || size > Int.MAX_VALUE) {
        malformedBox("box 大小非法：偏移 $offset type=0x${type.toString(16)} size=$size")
    }
    return Mp4Box(type, offset, headerSize, size.toInt())
}

internal fun childrenOf(data: ByteArray, parent: Mp4Box): List<Mp4Box> {
    val boxes = mutableListOf<Mp4Box>()
    var offset = parent.payloadStart
    while (offset < parent.end) {
        val box = readBox(data, offset, parent.end)
        boxes += box
        offset = box.end
    }
    return boxes
}

internal fun findChildOfType(data: ByteArray, parent: Mp4Box, type: Int): Mp4Box? {
    var offset = parent.payloadStart
    while (offset < parent.end) {
        val box = readBox(data, offset, parent.end)
        if (box.type == type) return box
        offset = box.end
    }
    return null
}

internal fun findChildrenOfType(data: ByteArray, parent: Mp4Box, type: Int): List<Mp4Box> {
    val result = mutableListOf<Mp4Box>()
    var offset = parent.payloadStart
    while (offset < parent.end) {
        val box = readBox(data, offset, parent.end)
        if (box.type == type) result += box
        offset = box.end
    }
    return result
}

internal fun malformedBox(message: String): Nothing =
    throw DemuxException.MalformedContainer(message)
