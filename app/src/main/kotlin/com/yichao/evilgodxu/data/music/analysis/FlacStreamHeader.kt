package com.yichao.evilgodxu.data.music.analysis

import java.io.InputStream

/**
 * 裸 FLAC 流的头部定位：越过 ID3v2 标签与全部元数据块，把流停在第一帧开头。
 *
 * 元数据块里有内嵌封面，几 MB 很常见，可以远大于解码窗口。让解码核在这段数据里
 * 逐字节碰帧头既慢（每个假同步都要过一遍帧头校验）又会把整段封面当成坏帧，
 * 所以这里按块头直接跳过，一字节一字节找帧只留给真的坏流。
 *
 * 不是裸 FLAC 流、或头部残缺时返回 -1，调用方退回逐字节找帧的老路。
 */
internal object FlacStreamHeader {

    private val FLAC_MARKER =
        byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte())
    private val ID3_TAG = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte())
    private const val ID3_HEADER_BYTES = 10
    // 标签头 flag 的第 4 位表示尾部另带 10 字节 footer
    private const val ID3_FOOTER_FLAG = 0x10
    private const val ID3_FOOTER_BYTES = 10
    // 元数据块头：1 字节类型（最高位标记末块）+ 3 字节块体长度
    private const val METADATA_HEADER_BYTES = 4
    private const val METADATA_LAST_FLAG = 0x80

    /**
     * 读完 ID3v2（若有）与元数据块后返回第一帧的字节偏移，
     * 此时 [input] 已停在该帧的第一个字节。失败返回 -1，[input] 位置不确定。
     */
    fun seekFirstFrame(input: InputStream): Long {
        val magic = ByteArray(FLAC_MARKER.size)
        if (!input.readFully(magic)) return -1
        var position = magic.size.toLong()
        if (!magic.hasFlacMarker(0)) {
            if (!magic.hasId3Tag()) return -1
            val rest = ByteArray(ID3_HEADER_BYTES - magic.size)
            if (!input.readFully(rest)) return -1
            val header = magic + rest
            // ID3v2 标签长度是 4 个 7 位字节
            val bodyBytes = ((header[6].toInt() and 0x7F) shl 21) or
                ((header[7].toInt() and 0x7F) shl 14) or
                ((header[8].toInt() and 0x7F) shl 7) or
                (header[9].toInt() and 0x7F)
            val footerBytes = if (header[5].toInt() and ID3_FOOTER_FLAG != 0) ID3_FOOTER_BYTES else 0
            val tagBytes = (bodyBytes + footerBytes).toLong()
            if (!input.skipFully(tagBytes)) return -1
            position += rest.size + tagBytes
            val marker = ByteArray(FLAC_MARKER.size)
            if (!input.readFully(marker)) return -1
            position += marker.size
            if (!marker.hasFlacMarker(0)) return -1
        }
        while (true) {
            val block = ByteArray(METADATA_HEADER_BYTES)
            if (!input.readFully(block)) return -1
            position += METADATA_HEADER_BYTES
            val isLast = block[0].toInt() and METADATA_LAST_FLAG != 0
            val length = ((block[1].toInt() and 0xFF) shl 16) or
                ((block[2].toInt() and 0xFF) shl 8) or
                (block[3].toInt() and 0xFF)
            if (!input.skipFully(length.toLong())) return -1
            position += length
            if (isLast) return position
        }
    }

    private fun ByteArray.hasFlacMarker(offset: Int): Boolean {
        for (index in FLAC_MARKER.indices) {
            if (this[offset + index] != FLAC_MARKER[index]) return false
        }
        return true
    }

    private fun ByteArray.hasId3Tag(): Boolean =
        this[0] == ID3_TAG[0] && this[1] == ID3_TAG[1] && this[2] == ID3_TAG[2]

    private fun InputStream.readFully(target: ByteArray): Boolean {
        var filled = 0
        while (filled < target.size) {
            val read = read(target, filled, target.size - filled)
            if (read < 0) return false
            filled += read
        }
        return true
    }

    // skip 可能少跳，也可能在文件尾返回 0，逐次补齐
    private fun InputStream.skipFully(count: Long): Boolean {
        var remaining = count
        while (remaining > 0) {
            val skipped = skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else if (read() < 0) {
                return false
            } else {
                remaining -= 1
            }
        }
        return true
    }
}
