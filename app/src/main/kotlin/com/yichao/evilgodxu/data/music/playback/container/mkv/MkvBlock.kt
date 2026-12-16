package com.yichao.evilgodxu.data.music.playback.container.mkv

/** lacing 样本数上限：计数 1 字节 + 1 */
internal const val MKV_MAX_LACING_SAMPLES = 256

/** 复用的块头解析结果 */
internal class MkvBlockHeader {
    var sampleCount: Int = 0
    var headerSize: Int = 0
    var timecode: Int = 0
    var keyframe: Boolean = false
    val sampleSizes: IntArray = IntArray(MKV_MAX_LACING_SAMPLES)
}

/** Matroska SimpleBlock / Block 头部解析：轨号、相对时间码、关键帧与三种 lacing 拆帧 */
internal object MkvBlockParser {

    private const val MIN_BLOCK_HEADER_BYTES = 4
    private const val FLAG_KEYFRAME = 0x80
    private const val LACING_MASK = 0x03
    private const val LACING_NONE = 0
    private const val LACING_XIPH = 1
    private const val LACING_FIXED = 2
    private const val LACING_EBML = 3

    /**
     * 从 [contentStart] 读取块头到 [out]；返回 false 表示块属于其它轨道（此时不保证 [out] 有效）。
     * 解析后 cursor 位置停在块头之后，调用方负责把 cursor 定位到块元素末尾。
     */
    fun parse(
        cursor: EbmlSource,
        contentStart: Long,
        contentSize: Int,
        targetTrack: Long,
        out: MkvBlockHeader,
    ): Boolean {
        if (contentSize < MIN_BLOCK_HEADER_BYTES) ebmlMalformed("Matroska 块过短：$contentSize")
        cursor.position = contentStart
        val trackNumber = cursor.readVarint(stripMarker = true)
        if (trackNumber != targetTrack) return false
        val timecodeHigh = cursor.readByte()
        val timecodeLow = cursor.readByte()
        val flags = cursor.readByte()
        out.timecode = ((timecodeHigh shl 8) or timecodeLow).toShort().toInt()
        out.keyframe = (flags and FLAG_KEYFRAME) != 0
        val lacing = (flags ushr 1) and LACING_MASK
        val sampleCount = if (lacing == LACING_NONE) 1 else cursor.readByte() + 1
        val sizes = out.sampleSizes
        when (lacing) {
            LACING_NONE -> {
                val headerSize = (cursor.position - contentStart).toInt()
                if (headerSize > contentSize) ebmlMalformed("Matroska 块头超过块大小")
                sizes[0] = contentSize - headerSize
            }

            LACING_FIXED -> {
                val headerSize = (cursor.position - contentStart).toInt()
                val payloadSize = contentSize - headerSize
                if (payloadSize < sampleCount) {
                    ebmlMalformed("固定 lacing 样本长度非法：载荷 $payloadSize 字节 / $sampleCount 帧")
                }
                val perSample = payloadSize / sampleCount
                for (index in 0 until sampleCount) sizes[index] = perSample
            }

            LACING_XIPH -> {
                var total = 0L
                for (index in 0 until sampleCount - 1) {
                    var size = 0
                    while (true) {
                        val value = cursor.readByte()
                        size += value
                        if (size > contentSize) ebmlMalformed("Xiph lacing 样本长度超过块大小")
                        if (value != 0xFF) break
                    }
                    sizes[index] = size
                    total += size
                }
                val headerSize = (cursor.position - contentStart).toInt()
                val last = contentSize - headerSize - total
                if (last < 0 || last > Int.MAX_VALUE) ebmlMalformed("Xiph lacing 末样本长度非法：$last")
                sizes[sampleCount - 1] = last.toInt()
            }

            else -> {
                var total = 0L
                var previous = 0
                for (index in 0 until sampleCount - 1) {
                    val first = cursor.readByte()
                    if (first == 0) ebmlMalformed("EBML lacing 长度前缀非法：0x00")
                    val leadingZeros = Integer.numberOfLeadingZeros(first) - 24
                    val lengthMask = 0x80 ushr leadingZeros
                    var value = (first and lengthMask.inv()).toLong()
                    repeat(leadingZeros) {
                        value = (value shl 8) or cursor.readByte().toLong()
                    }
                    if (index > 0) {
                        value -= (1L shl (6 + leadingZeros * 7)) - 1L
                    }
                    if (value !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) {
                        ebmlMalformed("EBML lacing 样本长度越界：$value")
                    }
                    val size = if (index == 0) value.toInt() else previous + value.toInt()
                    if (size < 0) ebmlMalformed("EBML lacing 累计样本长度为负：$size")
                    sizes[index] = size
                    previous = size
                    total += size
                }
                val headerSize = (cursor.position - contentStart).toInt()
                val last = contentSize - headerSize - total
                if (last < 0 || last > Int.MAX_VALUE) ebmlMalformed("EBML lacing 末样本长度非法：$last")
                sizes[sampleCount - 1] = last.toInt()
            }
        }
        out.sampleCount = sampleCount
        out.headerSize = (cursor.position - contentStart).toInt()
        if (out.headerSize > contentSize) ebmlMalformed("Matroska 块头超过块大小")
        return true
    }
}