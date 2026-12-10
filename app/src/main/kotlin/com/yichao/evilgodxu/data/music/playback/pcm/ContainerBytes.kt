package com.yichao.evilgodxu.data.music.playback.pcm

/** 容器头字段的字节读取：RIFF 系小端，AIFF 系大端 */
internal object ContainerBytes {

    fun matches(bytes: ByteArray, at: Int, text: String): Boolean {
        if (at < 0 || at + text.length > bytes.size) return false
        for (i in text.indices) {
            if (bytes[at + i].toInt() and 0xFF != text[i].code) return false
        }
        return true
    }

    fun ascii(bytes: ByteArray, at: Int, length: Int): String {
        if (at < 0 || at + length > bytes.size) return ""
        return String(bytes, at, length, Charsets.ISO_8859_1)
    }

    fun u16le(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    fun u32le(bytes: ByteArray, at: Int): Long =
        (bytes[at].toLong() and 0xFF) or
            ((bytes[at + 1].toLong() and 0xFF) shl 8) or
            ((bytes[at + 2].toLong() and 0xFF) shl 16) or
            ((bytes[at + 3].toLong() and 0xFF) shl 24)

    fun u16be(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)

    fun u32be(bytes: ByteArray, at: Int): Long =
        ((bytes[at].toLong() and 0xFF) shl 24) or
            ((bytes[at + 1].toLong() and 0xFF) shl 16) or
            ((bytes[at + 2].toLong() and 0xFF) shl 8) or
            (bytes[at + 3].toLong() and 0xFF)
}
