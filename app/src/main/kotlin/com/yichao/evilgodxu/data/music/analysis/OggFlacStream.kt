package com.yichao.evilgodxu.data.music.analysis

import com.yichao.evilgodxu.data.music.playback.flac.FlacSpecificConfig
import java.io.InputStream

/**
 * Ogg 封装的 FLAC：把页里的包还原成裸 FLAC 帧流，交给 FLAC 核按帧解。
 *
 * MediaExtractor 不认 .oga 里的 FLAC（取不到音轨），播放入口靠 media3 的容器，
 * 分析入口只能自己解页。首包是映射头（0x7F "FLAC" 再跟 fLaC 与 STREAMINFO），
 * 参数从这里取；其后每包即一帧，按顺序读出来就是核能逐帧前进的帧流。
 */
internal class OggFlacStream(path: String) : InputStream() {

    private val packets = OggOpusStream(path, headerPackets = 0, maxPacketBytes = MAX_PACKET_BYTES)
    private val packet = ByteArray(MAX_PACKET_BYTES)
    private var offset = 0
    private var length = 0

    /** 映射头里的 STREAMINFO；读不到就不是能解的 Ogg FLAC */
    val config: FlacSpecificConfig? = run {
        val size = packets.next(packet)
        if (size <= 0) null else parseMappingHeader(packet, size)
    }

    override fun read(): Int {
        if (!fill()) return -1
        return packet[offset++].toInt() and 0xFF
    }

    override fun read(target: ByteArray, targetOffset: Int, byteCount: Int): Int {
        if (byteCount == 0) return 0
        if (!fill()) return -1
        val count = minOf(byteCount, length - offset)
        System.arraycopy(packet, offset, target, targetOffset, count)
        offset += count
        return count
    }

    override fun close() = packets.close()

    // 当前包读完了就换下一个
    private fun fill(): Boolean {
        while (offset >= length) {
            val size = packets.next(packet)
            if (size < 0) return false
            if (size == 0) continue
            offset = 0
            length = size
        }
        return true
    }

    private fun parseMappingHeader(data: ByteArray, size: Int): FlacSpecificConfig? {
        // 映射头里 "fLaC" 之后就是标准流头，直接交给 STREAMINFO 解析
        var index = FLAC_MARKER_START
        while (index + FLAC_MARKER.size <= size) {
            if (FLAC_MARKER.indices.all { data[index + it] == FLAC_MARKER[it] }) {
                return FlacSpecificConfig.parse(data.copyOfRange(index, size))
            }
            index++
        }
        return null
    }

    private companion object {
        // 0x7F "FLAC" 与版本号之后才开始找
        const val FLAC_MARKER_START = 9
        // 一帧 24bit 立体声 4096 块长已近 24KB，跨页拼接留足余量
        const val MAX_PACKET_BYTES = 512 * 1024
        val FLAC_MARKER = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte())
    }
}