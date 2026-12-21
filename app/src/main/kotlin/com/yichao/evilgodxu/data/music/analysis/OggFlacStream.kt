package com.yichao.evilgodxu.data.music.analysis

import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.ogg.OggFlac
import com.yichao.evilgodxu.data.music.playback.flac.FlacSpecificConfig
import java.io.InputStream

/**
 * Ogg 封装的 FLAC：把页里的包还原成裸 FLAC 帧流，交给 FLAC 核按帧解。
 *
 * MediaExtractor 不认 .oga 里的 FLAC（取不到音轨），播放入口靠 media3 的容器，
 * 分析入口只能自己解页。首包是映射头（0x7F "FLAC" 再跟 fLaC 与 STREAMINFO），
 * 其后是各元数据块头部包，全部跳过后才是音频帧包。
 */
internal class OggFlacStream(path: String) : InputStream() {

    private val packets = OggOpusStream(path, headerPackets = 0, maxPacketBytes = MAX_PACKET_BYTES)
    private val packet = ByteArray(MAX_PACKET_BYTES)
    private var offset = 0
    private var length = 0
    // -1 表示映射头头部包计数为 0（数量未知），按末块标记逐个跳过
    private var headerPacketsRemaining = -1
    private var headersDone = false
    private var validHeader = true

    /** 映射头里的 STREAMINFO；读不到或映射结构非法就不是能解的 Ogg FLAC */
    val config: FlacSpecificConfig? = run {
        val size = packets.next(packet)
        if (size <= 0) {
            validHeader = false
            null
        } else {
            try {
                val mapping = OggFlac.parseMappingHeaderInfo(packet, size)
                if (mapping.headerPacketCount > 0 && mapping.streamInfoIsLast) {
                    validHeader = false
                    null
                } else {
                    headerPacketsRemaining = when {
                        mapping.headerPacketCount > 0 -> mapping.headerPacketCount
                        mapping.streamInfoIsLast -> 0
                        else -> -1
                    }
                    headersDone = headerPacketsRemaining == 0
                    FlacSpecificConfig.parse(packet.copyOfRange(FLAC_MARKER_OFFSET, size))
                }
            } catch (_: DemuxException) {
                validHeader = false
                null
            }
        }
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

    // 当前包读完了就换下一个；头部元数据包不交付
    private fun fill(): Boolean {
        while (offset >= length) {
            if (!validHeader) return false
            val size = packets.next(packet)
            if (size < 0) return false
            if (size == 0) continue
            if (!headersDone) {
                if (!consumeHeaderPacket(size)) return false
                continue
            }
            offset = 0
            length = size
        }
        return true
    }

    private fun consumeHeaderPacket(size: Int): Boolean {
        val isLast = try {
            OggFlac.metadataPacketIsLast(packet, size)
        } catch (_: DemuxException) {
            validHeader = false
            return false
        }
        if (headerPacketsRemaining > 0) {
            if (isLast != (headerPacketsRemaining == 1)) {
                validHeader = false
                return false
            }
            headerPacketsRemaining--
            if (headerPacketsRemaining == 0) headersDone = true
        } else if (isLast) {
            headersDone = true
        }
        return true
    }

    private companion object {
        // 0x7F "FLAC" + 版本 1.0 + 计数 2 字节之后就是 fLaC
        const val FLAC_MARKER_OFFSET = 9
        // 一帧 24bit 立体声 4096 块长已近 24KB，跨页拼接留足余量
        const val MAX_PACKET_BYTES = 512 * 1024
    }
}