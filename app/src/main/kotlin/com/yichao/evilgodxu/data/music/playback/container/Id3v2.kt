package com.yichao.evilgodxu.data.music.playback.container

/** ID3v2 标签头解析：只计算标签总长度，供容器跳过前缀，不做标签帧解码 */
internal object Id3v2 {

    fun skipTags(source: RandomAccessSource): Long {
        var position = 0L
        while (source.size - position >= HEADER_BYTES) {
            val header = source.readBytes(position, HEADER_BYTES)
            if (!ContainerBytes.matches(header, 0, MAGIC)) break
            val majorVersion = header[3].toInt() and 0xFF
            val minorVersion = header[4].toInt() and 0xFF
            val flags = header[5].toInt() and 0xFF
            if (majorVersion !in MIN_VERSION..MAX_VERSION || minorVersion == 0xFF) break
            if (((header[6].toInt() or header[7].toInt() or header[8].toInt() or header[9].toInt()) and 0x80) != 0) {
                break
            }
            val size = ((header[6].toInt() and 0x7F) shl 21) or
                ((header[7].toInt() and 0x7F) shl 14) or
                ((header[8].toInt() and 0x7F) shl 7) or
                (header[9].toInt() and 0x7F)
            val footerBytes = if (majorVersion >= 4 && (flags and FOOTER_FLAG) != 0) {
                FOOTER_BYTES
            } else {
                0L
            }
            val next = position + HEADER_BYTES + size + footerBytes
            if (next > source.size) break
            position = next
        }
        return position
    }

    private const val MAGIC = "ID3"
    private const val HEADER_BYTES = 10
    private const val FOOTER_BYTES = 10L
    private const val FOOTER_FLAG = 0x10
    private const val MIN_VERSION = 2
    private const val MAX_VERSION = 4
}
