package com.yichao.evilgodxu.data.music.playback.extractor

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import com.yichao.evilgodxu.data.music.playback.container.aac.AdtsFrameHeader
import com.yichao.evilgodxu.data.music.playback.container.aac.AdtsHeaders
import com.yichao.evilgodxu.data.music.playback.container.aac.AdtsStreamSignature
import com.yichao.evilgodxu.data.music.playback.container.amr.AmrBand
import com.yichao.evilgodxu.data.music.playback.container.ContainerBytes
import com.yichao.evilgodxu.data.music.playback.container.mp3.MpegAudioFrameHeader
import com.yichao.evilgodxu.data.music.playback.container.mp3.MpegAudioHeaders
import com.yichao.evilgodxu.data.music.playback.container.mp4.Mp4Container
import com.yichao.evilgodxu.data.music.playback.container.ogg.OggFlac
import com.yichao.evilgodxu.data.music.playback.container.ogg.OggOpus
import com.yichao.evilgodxu.data.music.playback.container.ogg.OggVorbis

/**
 * 各容器的头部嗅探：只 peek 不消费输入，判定口径与 Media3 对同格式的 sniff 一致。
 * 嗅探通过后由 [ContainerExtractor] 调用对应 [com.yichao.evilgodxu.data.music.playback.container.ContainerOpener] 正式打开。
 */
@OptIn(UnstableApi::class)
internal object ContainerSniffers {

    /** 与 Media3 `AdtsExtractor` 一致：跳过 ID3 后找 4 个同规格连续帧且总长超过 TS 包长 */
    fun adts(input: ExtractorInput): Boolean {
        val total = input.length
        if (total < AdtsHeaders.MIN_HEADER_BYTES) return false
        return try {
            val start = Id3Peek.skipTags(input, total)
            val scratch = ByteArray(AdtsHeaders.MIN_HEADER_BYTES)
            val header = AdtsFrameHeader()
            var signature: AdtsStreamSignature? = null
            var headerPosition = start
            var validFrames = 0
            var validBytes = 0L
            while (headerPosition - start < ADTS_SNIFF_BYTES) {
                if (!peekAt(input, headerPosition, scratch, scratch.size)) break
                val currentSignature = if (AdtsHeaders.parse(scratch, 0, header)) {
                    AdtsHeaders.signatureOf(header)
                } else {
                    null
                }
                val accepted = currentSignature != null &&
                    header.frameLength > MIN_ADTS_FRAME_BYTES &&
                    (validFrames == 0 || currentSignature == signature)
                if (!accepted) {
                    validFrames = 0
                    validBytes = 0L
                    headerPosition++
                    continue
                }
                signature = currentSignature
                validFrames++
                if (validFrames >= ADTS_REQUIRED_FRAMES && validBytes > TS_PACKET_SIZE) return true
                validBytes += header.frameLength
                headerPosition += header.frameLength
            }
            false
        } finally {
            input.resetPeekPosition()
        }
    }

    /** 与 Media3 `Mp3Extractor` 一致：跳过 ID3 后在限定范围内找 4 个同规格连续帧 */
    fun mp3(input: ExtractorInput): Boolean {
        val total = input.length
        return try {
            var position = Id3Peek.skipTags(input, total)
            val scratch = ByteArray(4)
            val header = MpegAudioFrameHeader()
            val candidate = MpegAudioFrameHeader()
            var validFrames = 0
            var searched = 0
            while (searched <= MP3_MAX_SEARCH_BYTES) {
                if (!peekAt(input, position, scratch, scratch.size)) break
                val headerData = MpegAudioHeaders.readIntBe(scratch, 0)
                val valid = MpegAudioHeaders.parse(headerData, header) &&
                    (validFrames == 0 || MpegAudioHeaders.matchesHeader(header, candidate))
                if (!valid) {
                    searched++
                    validFrames = 0
                    position++
                    continue
                }
                validFrames++
                if (validFrames == 1) candidate.copyFrom(header)
                if (validFrames == MP3_REQUIRED_FRAMES) return true
                position += header.frameSize
            }
            // 与 Media3 一致：到流尾时已找到至少一个完整帧头也算命中
            validFrames > 0
        } finally {
            input.resetPeekPosition()
        }
    }

    /**
     * FLAC：跳过 ID3 后要求 fLaC 标记。
     * 带 SEEKTABLE 的按表定位，无表的由容器层二分随机跳读定位，均由容器提取器接管。
     */
    fun flac(input: ExtractorInput): Boolean {
        val total = input.length
        return try {
            val start = Id3Peek.skipTags(input, total)
            val marker = ByteArray(FLAC_MARKER.length)
            if (!peekAt(input, start, marker, marker.size)) return false
            FLAC_MARKER.indices.all { marker[it] == FLAC_MARKER[it].code.toByte() }
        } finally {
            input.resetPeekPosition()
        }
    }

    /** 与 Media3 `OggExtractor` 一致：起始页须为带 BOS 标志的合法 Ogg 页，首包为 Opus/Vorbis/FLAC 映射头 */
    fun ogg(input: ExtractorInput): Boolean {
        val total = input.length
        if (total < OGG_PAGE_HEADER_BYTES) return false
        return try {
            val header = ByteArray(OGG_PAGE_HEADER_BYTES)
            if (!peekAt(input, 0L, header, header.size)) return false
            if (!matchesAscii(header, "OggS")) return false
            if (header[4].toInt() != 0) return false
            if ((header[5].toInt() and OGG_FLAG_BOS) == 0) return false
            val segmentCount = header[26].toInt() and 0xFF
            if (segmentCount == 0) return false
            val segmentTableOffset = OGG_PAGE_HEADER_BYTES.toLong()
            if (segmentTableOffset + segmentCount > total) return false
            val lacing = ByteArray(segmentCount)
            if (!peekAt(input, segmentTableOffset, lacing, segmentCount)) return false
            var firstPacketSize = 0
            var packetComplete = false
            for (index in 0 until segmentCount) {
                val value = lacing[index].toInt() and 0xFF
                if (!packetComplete) {
                    firstPacketSize += value
                    if (value < OGG_MAX_LACING_VALUE) packetComplete = true
                }
            }
            if (firstPacketSize <= 0) return false
            val probeLength = minOf(firstPacketSize, OGG_FIRST_PACKET_PROBE_BYTES)
            val bodyOffset = segmentTableOffset + segmentCount
            if (bodyOffset + probeLength > total) return false
            val packet = ByteArray(probeLength)
            if (!peekAt(input, bodyOffset, packet, probeLength)) return false
            OggOpus.isOpusHead(packet, probeLength) ||
                OggVorbis.isHeader(packet, probeLength, OGG_VORBIS_IDENTIFICATION_HEADER) ||
                OggFlac.isMappingHeader(packet, probeLength)
        } finally {
            input.resetPeekPosition()
        }
    }

    /**
     * MP4 家族（含分片 fMP4）：在起始若干 box 内出现兼容品牌的 ftyp，或先遇到 moov/mdat/moof。
     * 与 Media3 Sniffer 同口径接受无 ftyp 的 QuickTime 布局；是否分片由容器层打开时再判定。
     */
    fun mp4(input: ExtractorInput): Boolean {
        val total = input.length
        if (total < MP4_MIN_BOX_BYTES) return false
        return try {
            var position = 0L
            var searched = 0
            while (searched < MP4_SNIFF_BYTES && position + MP4_MIN_BOX_BYTES <= total) {
                val available = minOf(MP4_LONG_HEADER_BYTES.toLong(), total - position).toInt()
                val header = ByteArray(available)
                if (!peekAt(input, position, header, available)) return false
                val size32 = readU32(header, 0)
                val type = String(header, 4, 4, Charsets.ISO_8859_1)
                var headerSize = MP4_MIN_BOX_BYTES
                var size = size32
                if (size32 == 1L) {
                    if (available < MP4_LONG_HEADER_BYTES) return false
                    size = readU64(header, 8)
                    headerSize = MP4_LONG_HEADER_BYTES.toLong()
                } else if (size32 == 0L) {
                    size = total - position
                }
                if (size < headerSize) {
                    if (type == "free" && headerSize == MP4_MIN_BOX_BYTES) {
                        size = MP4_MIN_BOX_BYTES
                    } else {
                        return false
                    }
                }
                if (position + size > total) {
                    return type == "mdat"
                }
                when (type) {
                    "ftyp" -> {
                        val payloadSize = size - headerSize
                        if (payloadSize < MP4_MIN_FTYP_PAYLOAD) return false
                        val payloadLength = minOf(payloadSize, MP4_MAX_FTYP_PAYLOAD).toInt()
                        val payload = ByteArray(payloadLength)
                        if (!peekAt(input, position + headerSize, payload, payloadLength)) return false
                        if (!Mp4Container.isFtypCompatible(payload)) return false
                        searched += size.toInt()
                        position += size
                    }

                    "moov", "moof" -> return true
                    "mdat" -> return true
                    else -> {
                        searched += size.toInt()
                        position += size
                    }
                }
            }
            false
        } finally {
            input.resetPeekPosition()
        }
    }

    private fun readU32(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (index in 0 until 4) {
            value = (value shl 8) or (bytes[offset + index].toLong() and 0xFF)
        }
        return value
    }

    private fun readU64(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (index in 0 until 8) {
            value = (value shl 8) or (bytes[offset + index].toLong() and 0xFF)
        }
        return value
    }

    /**
     * MKV/WebM：与 Media3 `Sniffer` 一致，在前 1024 字节内找 EBML 头，头部长度合法且其内容恰好铺满头部。
     * DocType 是否为 matroska/webm 由容器层打开时再判定。
     */
    fun mkv(input: ExtractorInput): Boolean {
        val total = input.length
        if (total < MKV_EBML_ID_BYTES) return false
        val probeLength = minOf(total, MKV_PROBE_LIMIT.toLong()).toInt()
        val bytes = ByteArray(probeLength)
        return try {
            if (!peekAt(input, 0L, bytes, probeLength)) return false
            var index = 0
            val searchEnd = minOf(probeLength, MKV_SEARCH_BYTES)
            while (true) {
                if (index + MKV_EBML_ID_BYTES > searchEnd) return false
                val tag = readU32(bytes, index).toInt()
                if (tag == MKV_EBML_ID) break
                index++
            }
            index += MKV_EBML_ID_BYTES
            val headerSize = readVint(bytes, index, probeLength, keepMarker = false)
            if (headerSize.value == Long.MIN_VALUE) return false
            index += headerSize.length
            val headerStart = index.toLong()
            if (headerStart + headerSize.value >= total) return false
            val headerEnd = headerStart + headerSize.value
            var position = index.toLong()
            while (position < headerEnd) {
                val id = readVint(bytes, position.toInt(), probeLength, keepMarker = true)
                if (id.value == Long.MIN_VALUE) return false
                position += id.length
                val size = readVint(bytes, position.toInt(), probeLength, keepMarker = false)
                if (size.value < 0L || size.value > Int.MAX_VALUE) return false
                position += size.length + size.value
            }
            position == headerEnd
        } catch (truncated: IndexOutOfBoundsException) {
            false
        } finally {
            input.resetPeekPosition()
        }
    }

    private class Vint(val value: Long, val length: Int)

    private fun readVint(bytes: ByteArray, offset: Int, limit: Int, keepMarker: Boolean): Vint {
        if (offset >= limit) return Vint(Long.MIN_VALUE, 0)
        val first = bytes[offset].toInt() and 0xFF
        if (first == 0) return Vint(Long.MIN_VALUE, 0)
        var mask = 0x80
        var extra = 0
        while ((first and mask) == 0) {
            mask = mask shr 1
            extra++
        }
        if (offset + 1 + extra > limit) return Vint(Long.MIN_VALUE, 0)
        var value = if (keepMarker) first.toLong() else (first and mask.inv()).toLong()
        for (index in 0 until extra) {
            value = (value shl 8) or (bytes[offset + 1 + index].toLong() and 0xFF)
        }
        return Vint(value, extra + 1)
    }

    /** WAV：RIFF/WAVE 且 fmt 为未压缩 PCM（8/16/24/32 位）或 IEEE 浮点（32/64 位）；压缩变体留给 Media3 兜底 */
    fun wav(input: ExtractorInput): Boolean {
        val total = input.length
        if (total < WAV_RIFF_HEADER_BYTES) return false
        val probeLength = minOf(total, WAV_PROBE_BYTES.toLong()).toInt()
        val bytes = ByteArray(probeLength)
        return try {
            if (!peekAt(input, 0L, bytes, probeLength)) return false
            if (!matchesAscii(bytes, "RIFF")) return false
            if (!ContainerBytes.matches(bytes, 8, "WAVE")) return false
            var position = WAV_RIFF_HEADER_BYTES
            while (position + WAV_CHUNK_HEADER_BYTES <= probeLength) {
                val id = ContainerBytes.ascii(bytes, position, 4)
                val size = ContainerBytes.u32le(bytes, position + 4)
                val bodyStart = position + WAV_CHUNK_HEADER_BYTES
                if (id == "fmt ") {
                    if (size < WAV_MIN_FMT_BYTES || bodyStart + WAV_MIN_FMT_BYTES > probeLength) {
                        return false
                    }
                    return isPcmOrFloatFormat(bytes, bodyStart, size)
                }
                val padded = size + (size and 1L)
                if (padded > Int.MAX_VALUE) return false
                position = (bodyStart + padded).toInt()
            }
            false
        } finally {
            input.resetPeekPosition()
        }
    }

    private fun isPcmOrFloatFormat(bytes: ByteArray, offset: Int, fmtSize: Long): Boolean {
        val tag = ContainerBytes.u16le(bytes, offset)
        val subFormat = if (tag == WAV_FORMAT_EXTENSIBLE && fmtSize >= WAV_EXTENSIBLE_END) {
            ContainerBytes.u16le(bytes, offset + WAV_EXTENSIBLE_SUBFORMAT_OFFSET)
        } else {
            tag
        }
        val bits = ContainerBytes.u16le(bytes, offset + WAV_BITS_PER_SAMPLE_OFFSET)
        return when (subFormat) {
            WAV_FORMAT_PCM -> bits == 8 || bits == 16 || bits == 24 || bits == 32
            WAV_FORMAT_IEEE_FLOAT -> bits == 32 || bits == 64
            else -> false
        }
    }

    /** AMR：文件头签名即窄带/宽带的分界 */
    fun amr(input: ExtractorInput): Boolean {
        val total = input.length
        val wideBandSignature = AmrBand.WideBand.signature
        val narrowBandSignature = AmrBand.NarrowBand.signature
        if (total < narrowBandSignature.length) return false
        return try {
            val probeLength = minOf(total, wideBandSignature.length.toLong()).toInt()
            val head = ByteArray(probeLength)
            peekAt(input, 0L, head, probeLength) &&
                (
                    matchesAscii(head, wideBandSignature) ||
                        matchesAscii(head, narrowBandSignature)
                    )
        } finally {
            input.resetPeekPosition()
        }
    }

    private fun matchesAscii(bytes: ByteArray, expected: String): Boolean {
        if (bytes.size < expected.length) return false
        return expected.indices.all { bytes[it] == expected[it].code.toByte() }
    }

    /** 把 peek 位置移到绝对偏移 [position] 并读取 [length] 字节，不改动正式读取位置 */
    private fun peekAt(
        input: ExtractorInput,
        position: Long,
        buffer: ByteArray,
        length: Int,
    ): Boolean {
        if (position < 0L || position > Int.MAX_VALUE.toLong()) return false
        if (position + length > input.length) return false
        input.resetPeekPosition()
        if (position > 0L && !input.advancePeekPosition(position.toInt(), true)) return false
        return input.peekFully(buffer, 0, length, true)
    }

    /** 以 peek 方式跳过起始处连续的 ID3v2 标签，返回音频起点偏移；不消费输入 */
    private object Id3Peek {
        fun skipTags(input: ExtractorInput, totalLength: Long): Long {
            var position = 0L
            val header = ByteArray(ID3_HEADER_BYTES)
            while (position + ID3_HEADER_BYTES <= totalLength) {
                input.resetPeekPosition()
                if (position > 0L) {
                    if (position > Int.MAX_VALUE.toLong()) break
                    if (!input.advancePeekPosition(position.toInt(), true)) break
                }
                if (!input.peekFully(header, 0, ID3_HEADER_BYTES, true)) break
                if (!matchesAscii(header, ID3_MAGIC)) break
                val majorVersion = header[3].toInt() and 0xFF
                val minorVersion = header[4].toInt() and 0xFF
                val flags = header[5].toInt() and 0xFF
                if (majorVersion !in ID3_MIN_VERSION..ID3_MAX_VERSION || minorVersion == 0xFF) break
                if (((header[6].toInt() or header[7].toInt() or header[8].toInt() or header[9].toInt()) and 0x80) != 0) {
                    break
                }
                val size = ((header[6].toInt() and 0x7F) shl 21) or
                    ((header[7].toInt() and 0x7F) shl 14) or
                    ((header[8].toInt() and 0x7F) shl 7) or
                    (header[9].toInt() and 0x7F)
                val footerBytes = if (majorVersion >= 4 && (flags and ID3_FOOTER_FLAG) != 0) {
                    ID3_FOOTER_BYTES
                } else {
                    0L
                }
                val next = position + ID3_HEADER_BYTES + size + footerBytes
                if (next > totalLength) break
                position = next
            }
            return position
        }

        private const val ID3_MAGIC = "ID3"
        private const val ID3_HEADER_BYTES = 10
        private const val ID3_FOOTER_BYTES = 10L
        private const val ID3_FOOTER_FLAG = 0x10
        private const val ID3_MIN_VERSION = 2
        private const val ID3_MAX_VERSION = 4
    }

    private const val ADTS_SNIFF_BYTES = 8 * 1024
    private const val ADTS_REQUIRED_FRAMES = 4
    private const val MIN_ADTS_FRAME_BYTES = 6
    private const val TS_PACKET_SIZE = 188L

    private const val MP3_REQUIRED_FRAMES = 4
    private const val MP3_MAX_SEARCH_BYTES = 128 * 1024

    private const val FLAC_MARKER = "fLaC"
    private const val OGG_PAGE_HEADER_BYTES = 27
    private const val OGG_FLAG_BOS = 0x02
    private const val OGG_MAX_LACING_VALUE = 255
    private const val OGG_FIRST_PACKET_PROBE_BYTES = 4 * 1024
    private const val OGG_VORBIS_IDENTIFICATION_HEADER = 0x01

    private const val MP4_MIN_BOX_BYTES = 8L
    private const val MP4_LONG_HEADER_BYTES = 16
    private const val MP4_MIN_FTYP_PAYLOAD = 8L
    private const val MP4_MAX_FTYP_PAYLOAD = 4096L
    private const val MP4_SNIFF_BYTES = 4096

    private const val MKV_EBML_ID = 0x1A45DFA3
    private const val MKV_EBML_ID_BYTES = 4
    private const val MKV_SEARCH_BYTES = 1024
    private const val MKV_PROBE_LIMIT = 4096

    private const val WAV_RIFF_HEADER_BYTES = 12
    private const val WAV_CHUNK_HEADER_BYTES = 8
    private const val WAV_MIN_FMT_BYTES = 16L
    private const val WAV_PROBE_BYTES = 4096
    private const val WAV_BITS_PER_SAMPLE_OFFSET = 14
    private const val WAV_EXTENSIBLE_SUBFORMAT_OFFSET = 24
    private const val WAV_EXTENSIBLE_END = 26L
    private const val WAV_FORMAT_PCM = 0x0001
    private const val WAV_FORMAT_IEEE_FLOAT = 0x0003
    private const val WAV_FORMAT_EXTENSIBLE = 0xFFFE

}