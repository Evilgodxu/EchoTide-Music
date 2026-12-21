package com.yichao.evilgodxu.data.music.playback.container.ogg

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import java.nio.ByteBuffer

/** Ogg FLAC 映射头解析与 FLAC 帧块长读取 */
internal object OggFlac {

    private const val MAPPING_MARKER = 0x7F
    internal const val MAPPING_HEADER_BYTES = 51
    private const val HEADER_COUNT_OFFSET = 7
    private const val STREAMINFO_HEADER_BYTE = 13
    private const val LAST_BLOCK_FLAG = 0x80
    private const val FORBIDDEN_BLOCK_TYPE = 127
    private const val FLAC_MARKER = "FLAC"
    private const val STREAM_MARKER = "fLaC"
    private const val STREAMINFO_BLOCK_TYPE = 0
    private const val STREAMINFO_BYTES = 34
    private const val METADATA_HEADER_BYTES = 4
    private const val MAX_SAMPLE_RATE = 1_048_575
    private const val MAX_CHANNELS = 8
    private const val MIN_BITS_PER_SAMPLE = 4
    private const val MAX_BITS_PER_SAMPLE = 32
    private const val MIN_BLOCK_SIZE = 16
    private const val MAX_BLOCK_SIZE = 65_535
    private const val TOTAL_SAMPLES_MASK = 0xFFFFFFFFFL

    /** 映射头里的 STREAMINFO 与头部包计数；[streamInfoIsLast] 为 STREAMINFO 元数据块头的末块位 */
    data class MappingHeader(
        val format: FlacStreamFormat,
        val headerPacketCount: Int,
        val streamInfoIsLast: Boolean,
    )

    fun isMappingHeader(bytes: ByteArray, length: Int): Boolean {
        if (length < 5) return false
        if ((bytes[0].toInt() and 0xFF) != MAPPING_MARKER) return false
        for (index in FLAC_MARKER.indices) {
            if (bytes[1 + index] != FLAC_MARKER[index].code.toByte()) return false
        }
        return true
    }

    fun parseMappingHeaderInfo(bytes: ByteArray, length: Int): MappingHeader {
        if (length != MAPPING_HEADER_BYTES || !isMappingHeader(bytes, length)) {
            throw DemuxException.MalformedContainer("Ogg FLAC 映射头不完整或长度非法：$length")
        }
        if ((bytes[5].toInt() and 0xFF) != 1 || (bytes[6].toInt() and 0xFF) != 0) {
            throw DemuxException.MalformedContainer(
                "Ogg FLAC 映射版本不受支持：" +
                    "${bytes[5].toInt() and 0xFF}.${bytes[6].toInt() and 0xFF}",
            )
        }
        for (index in STREAM_MARKER.indices) {
            if (bytes[9 + index] != STREAM_MARKER[index].code.toByte()) {
                throw DemuxException.MalformedContainer("Ogg FLAC 映射头缺少 fLaC 标记")
            }
        }
        val blockType = bytes[STREAMINFO_HEADER_BYTE].toInt() and 0x7F
        val blockLength = readU24be(bytes, 14)
        if (blockType != STREAMINFO_BLOCK_TYPE || blockLength != STREAMINFO_BYTES) {
            throw DemuxException.MalformedContainer(
                "Ogg FLAC 映射头首个元数据块不是 STREAMINFO：type=$blockType length=$blockLength",
            )
        }
        return MappingHeader(
            format = parseStreamInfo(bytes, 17),
            headerPacketCount = readU16be(bytes, HEADER_COUNT_OFFSET),
            streamInfoIsLast = (bytes[STREAMINFO_HEADER_BYTE].toInt() and LAST_BLOCK_FLAG) != 0,
        )
    }

    fun parseMappingHeader(bytes: ByteArray, length: Int): FlacStreamFormat =
        parseMappingHeaderInfo(bytes, length).format

    /** 校验单个头部包是一个完整元数据块，返回该块的末块标记 */
    fun metadataPacketIsLast(bytes: ByteArray, length: Int): Boolean {
        if (length < METADATA_HEADER_BYTES) {
            throw DemuxException.MalformedContainer("Ogg FLAC 头部包长度不足：$length")
        }
        val header = bytes[0].toInt() and 0xFF
        val type = header and 0x7F
        if (type == FORBIDDEN_BLOCK_TYPE) {
            throw DemuxException.MalformedContainer("Ogg FLAC 头部包含禁用元数据块类型 127")
        }
        val blockLength = readU24be(bytes, 1)
        if (blockLength != length - METADATA_HEADER_BYTES) {
            throw DemuxException.MalformedContainer(
                "Ogg FLAC 头部包不是单个元数据块：声明 $blockLength，实长 ${length - METADATA_HEADER_BYTES}",
            )
        }
        return (header and LAST_BLOCK_FLAG) != 0
    }

    /** 从 FLAC 帧头读取块长；无效键或截断帧返回 0，由调用方跳过 */
    fun frameBlockSize(bytes: ByteArray, length: Int): Int {
        if (length < 4) return 0
        if ((bytes[0].toInt() and 0xFF) != 0xFF) return 0
        val blockSizeKey = (bytes[2].toInt() and 0xFF) ushr 4
        var position = 4
        if (blockSizeKey == 6 || blockSizeKey == 7) {
            if (position >= length) return 0
            val first = bytes[position].toInt() and 0xFF
            val continuation: Int = when {
                (first and 0x80) == 0 -> 0
                (first and 0xE0) == 0xC0 -> 1
                (first and 0xF0) == 0xE0 -> 2
                (first and 0xF8) == 0xF0 -> 3
                (first and 0xFC) == 0xF8 -> 4
                (first and 0xFE) == 0xFC -> 5
                first == 0xFE -> 6
                else -> return 0
            }
            position += 1 + continuation
            if (position > length) return 0
        }
        return when (blockSizeKey) {
            1 -> 192
            in 2..5 -> 576 shl (blockSizeKey - 2)
            6 -> if (position < length) (bytes[position].toInt() and 0xFF) + 1 else 0
            7 -> if (position + 1 < length) {
                (((bytes[position].toInt() and 0xFF) shl 8) or
                    (bytes[position + 1].toInt() and 0xFF)) + 1
            } else {
                0
            }

            in 8..15 -> 256 shl (blockSizeKey - 8)
            else -> 0
        }
    }

    private fun parseStreamInfo(bytes: ByteArray, offset: Int): FlacStreamFormat {
        val minBlockSize = readU16be(bytes, offset)
        val maxBlockSize = readU16be(bytes, offset + 2)
        val minFrameSize = readU24be(bytes, offset + 4)
        val maxFrameSize = readU24be(bytes, offset + 7)
        val packed = readLongBe(bytes, offset + 10)
        val sampleRate = (packed ushr 44).toInt()
        val channelCount = ((packed ushr 41).toInt() and 0x7) + 1
        val bitsPerSample = ((packed ushr 36).toInt() and 0x1F) + 1
        val totalSamples = packed and TOTAL_SAMPLES_MASK
        val valid = sampleRate in 1..MAX_SAMPLE_RATE &&
            channelCount in 1..MAX_CHANNELS &&
            bitsPerSample in MIN_BITS_PER_SAMPLE..MAX_BITS_PER_SAMPLE &&
            minBlockSize in MIN_BLOCK_SIZE..MAX_BLOCK_SIZE &&
            maxBlockSize in MIN_BLOCK_SIZE..MAX_BLOCK_SIZE &&
            minBlockSize <= maxBlockSize
        if (!valid) {
            throw DemuxException.MalformedContainer(
                "Ogg FLAC STREAMINFO 参数非法：采样率 $sampleRate，声道 $channelCount，" +
                    "位深 $bitsPerSample，块长 $minBlockSize..$maxBlockSize",
            )
        }
        return FlacStreamFormat(
            sampleRate = sampleRate,
            channelCount = channelCount,
            bitsPerSample = bitsPerSample,
            minBlockSize = minBlockSize,
            maxBlockSize = maxBlockSize,
            minFrameSize = minFrameSize,
            maxFrameSize = maxFrameSize,
            totalSamples = totalSamples,
        )
    }

    private fun readU16be(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun readU24be(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            (bytes[offset + 2].toInt() and 0xFF)

    private fun readLongBe(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (index in 0 until 8) {
            value = (value shl 8) or (bytes[offset + index].toLong() and 0xFF)
        }
        return value
    }
}

/** Ogg FLAC 流打开：解析映射头，跳过其余元数据包，定位首个 FLAC 帧 */
internal object OggFlacStream {

    fun open(
        source: RandomAccessSource,
        reader: OggPacketReader,
        serialNumber: Long,
    ): AudioDemuxer {
        val mapping = OggFlac.parseMappingHeaderInfo(reader.bytes, reader.length)
        val format = mapping.format
        val firstPageOffset = reader.packetStartPageOffset
        validateMappingPage(source, firstPageOffset, serialNumber)
        consumeHeaderPackets(reader, mapping)
        if (!reader.next()) {
            throw DemuxException.MalformedContainer("Ogg FLAC 缺少音频帧")
        }
        if (reader.length <= 0 || (reader.bytes[0].toInt() and 0xFF) != 0xFF ||
            OggFlac.frameBlockSize(reader.bytes, reader.length) <= 0
        ) {
            throw DemuxException.MalformedContainer("Ogg FLAC 首个音频包不是有效 FLAC 帧")
        }
        val dataStartOffset = reader.packetStartOffset
        val firstAudioPageOffset = reader.packetStartPageOffset
        validateHeaderPages(source, firstPageOffset, firstAudioPageOffset, serialNumber)
        validateFirstAudioPage(source, firstAudioPageOffset, dataStartOffset, serialNumber)
        val lastGranule = findLastOggGranule(source, serialNumber, firstAudioPageOffset)
            ?: throw DemuxException.MalformedContainer("Ogg FLAC 缺少有效的末页 granule")
        val totalGranules = if (format.totalSamples > 0L) format.totalSamples else lastGranule
        val seekIndex = OggSeekIndex(
            source = source,
            serialNumber = serialNumber,
            firstAudioPageOffset = firstAudioPageOffset,
            sampleRate = format.sampleRate,
            durationGranules = totalGranules,
        )
        val info = AudioStreamInfo(
            format = format,
            dataStartOffset = dataStartOffset,
            dataLengthBytes = source.size - dataStartOffset,
            durationUs = seekIndex.durationUs,
        )
        return OggFlacDemuxer(
            source = source,
            info = info,
            format = format,
            seekIndex = seekIndex,
            reader = reader,
            dataStartOffset = dataStartOffset,
            firstAudioPageOffset = firstAudioPageOffset,
        )
    }

    private fun consumeHeaderPackets(reader: OggPacketReader, mapping: OggFlac.MappingHeader) {
        val count = mapping.headerPacketCount
        if (count > 0 && mapping.streamInfoIsLast) {
            throw DemuxException.MalformedContainer("Ogg FLAC 头部包计数与 STREAMINFO 末块位矛盾")
        }
        if (count > 0) {
            for (index in 0 until count) {
                if (!reader.next()) {
                    throw DemuxException.MalformedContainer("Ogg FLAC 头部包不足：声明 $count 个")
                }
                val last = OggFlac.metadataPacketIsLast(reader.bytes, reader.length)
                if (last != (index == count - 1)) {
                    throw DemuxException.MalformedContainer("Ogg FLAC 头部包末块标记与计数不符")
                }
            }
            return
        }
        if (mapping.streamInfoIsLast) return
        while (true) {
            if (!reader.next()) {
                throw DemuxException.MalformedContainer("Ogg FLAC 头部包缺少末块标记")
            }
            if (OggFlac.metadataPacketIsLast(reader.bytes, reader.length)) return
        }
    }

    private fun validateMappingPage(
        source: RandomAccessSource,
        pageOffset: Long,
        serialNumber: Long,
    ) {
        val probe = OggPageReader(source)
        if (!probe.loadPageAt(pageOffset)) {
            throw DemuxException.MalformedContainer("Ogg FLAC 首页损坏：偏移 $pageOffset")
        }
        val header = probe.header
        if (header.serialNumber != serialNumber || header.granulePosition != 0L ||
            !header.isBos || header.isContinued || header.segmentCount != 1 ||
            header.laces[0] != OggFlac.MAPPING_HEADER_BYTES ||
            header.bodySize != OggFlac.MAPPING_HEADER_BYTES
        ) {
            throw DemuxException.MalformedContainer("Ogg FLAC 首页必须只含 51 字节映射头")
        }
    }

    private fun validateHeaderPages(
        source: RandomAccessSource,
        firstPageOffset: Long,
        firstAudioPageOffset: Long,
        serialNumber: Long,
    ) {
        if (firstAudioPageOffset <= firstPageOffset) {
            throw DemuxException.MalformedContainer("Ogg FLAC 首个音频包必须位于新页")
        }
        val probe = OggPageReader(source)
        var offset = firstPageOffset
        while (offset < firstAudioPageOffset) {
            if (!probe.loadPageAt(offset)) {
                throw DemuxException.MalformedContainer("Ogg FLAC 头部页损坏：偏移 $offset")
            }
            val header = probe.header
            if (header.serialNumber != serialNumber) {
                throw DemuxException.MalformedContainer("Ogg FLAC 头部页逻辑流不一致")
            }
            if (header.granulePosition != 0L) {
                throw DemuxException.MalformedContainer("Ogg FLAC 头部页 granule 非 0：${header.granulePosition}")
            }
            val next = header.pageEnd
            if (next <= offset || next > firstAudioPageOffset) {
                throw DemuxException.MalformedContainer("Ogg FLAC 头部页越过首个音频页")
            }
            offset = next
        }
        if (offset != firstAudioPageOffset) {
            throw DemuxException.MalformedContainer("Ogg FLAC 头部页不连续")
        }
    }

    private fun validateFirstAudioPage(
        source: RandomAccessSource,
        pageOffset: Long,
        dataStartOffset: Long,
        serialNumber: Long,
    ) {
        val probe = OggPageReader(source)
        if (!probe.loadPageAt(pageOffset)) {
            throw DemuxException.MalformedContainer("Ogg FLAC 首个音频页损坏")
        }
        val header = probe.header
        if (header.serialNumber != serialNumber || header.isContinued ||
            dataStartOffset != pageOffset + header.headerSize
        ) {
            throw DemuxException.MalformedContainer("Ogg FLAC 首个音频包未从新页起始")
        }
    }
}

/**
 * Ogg FLAC 解复用：逐个交付 FLAC 帧，时间按帧头块长累计样本数换算。
 * 元数据包与非音频包跳过；定位落到页边界后跳过目标之前的帧。
 */
internal class OggFlacDemuxer(
    private val source: RandomAccessSource,
    override val info: AudioStreamInfo,
    private val format: FlacStreamFormat,
    override val seekIndex: OggSeekIndex,
    private val reader: OggPacketReader,
    private val dataStartOffset: Long,
    private val firstAudioPageOffset: Long,
) : AudioDemuxer {

    private var pendingPacket: Boolean = true
    private var currentGranule: Long = 0L
    private var skipTargetGranule: Long = -1L
    private var finished: Boolean = false

    override fun seek(timeUs: Long): SeekTarget {
        val resolution = seekIndex.resolveDetail(timeUs)
        val target = resolution.target
        pendingPacket = false
        finished = false
        if (!seekIndex.isSeekable) {
            reader.startAt(firstAudioPageOffset)
            currentGranule = 0L
            skipTargetGranule = -1L
            return target
        }
        if (target.byteOffset >= source.size) {
            finished = true
            currentGranule = resolution.startGranule
            skipTargetGranule = -1L
            return target
        }
        reader.startAt(target.byteOffset)
        currentGranule = resolution.startGranule
        val clampedUs = timeUs.coerceIn(0L, seekIndex.durationUs)
        skipTargetGranule = if (clampedUs <= 0L) -1L else granuleAtTime(clampedUs)
        return target
    }

    override fun read(packet: PacketBuffer): DemuxRead {
        val payload = packet.payload
        if (finished) return finish(payload)
        while (true) {
            val available = if (pendingPacket) {
                pendingPacket = false
                true
            } else {
                reader.next()
            }
            if (!available) return finish(payload)
            if (reader.packetStartOffset < dataStartOffset) continue
            if (reader.length <= 0) continue
            if ((reader.bytes[0].toInt() and 0xFF) != 0xFF) continue
            val frameSamples = OggFlac.frameBlockSize(reader.bytes, reader.length)
            if (frameSamples <= 0) continue
            val startGranule = currentGranule
            val endGranule = startGranule + frameSamples
            currentGranule = endGranule
            if (skipTargetGranule >= 0L) {
                if (endGranule < skipTargetGranule) continue
                skipTargetGranule = -1L
            }
            val frameLength = reader.length
            require(payload.capacity() >= frameLength) {
                "包缓冲容量 ${payload.capacity()} 不足容纳 FLAC 帧（$frameLength 字节）"
            }
            payload.clear()
            payload.limit(frameLength)
            payload.put(reader.bytes, 0, frameLength)
            payload.flip()
            packet.timeUs = AudioTime.samplesToDurationUs(startGranule, format.sampleRate)
            packet.durationUs = AudioTime.samplesToDurationUs(endGranule, format.sampleRate) -
                packet.timeUs
            packet.isKeyframe = true
            return DemuxRead.Packet
        }
    }

    private fun granuleAtTime(timeUs: Long): Long {
        val maxScaledTimeUs = Long.MAX_VALUE / format.sampleRate
        return (timeUs.coerceAtMost(maxScaledTimeUs) * format.sampleRate) /
            AudioTime.MICROS_PER_SECOND
    }

    private fun finish(payload: ByteBuffer): DemuxRead {
        finished = true
        payload.clear()
        payload.limit(0)
        return DemuxRead.EndOfStream
    }

    override fun close() {
        source.close()
    }
}
