package com.yichao.evilgodxu.data.music.playback.container.ogg

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import com.yichao.evilgodxu.data.music.playback.container.VorbisStreamFormat
import java.nio.ByteBuffer

/** Vorbis 头部与包结构解析：identification/comment/setup 三头、模式块长与包样本数 */
internal object OggVorbis {

    private const val IDENTIFICATION_HEADER_MIN_BYTES = 30
    private const val IDENTIFICATION_HEADER_TYPE = 0x01
    private const val COMMENT_HEADER_TYPE = 0x03
    private const val SETUP_HEADER_TYPE = 0x05
    private const val VORBIS_MARKER = "vorbis"
    private const val FRAMING_BIT = 0x01
    private const val MIN_BLOCK_EXPONENT = 6
    private const val MAX_BLOCK_EXPONENT = 13

    internal class Identification(
        val sampleRate: Int,
        val channelCount: Int,
        val blockSize0: Int,
        val blockSize1: Int,
        val bitrateMaximum: Int,
        val bitrateNominal: Int,
        val bitrateMinimum: Int,
        val rawHeader: ByteArray,
    )

    fun isHeader(bytes: ByteArray, length: Int, type: Int): Boolean {
        if (length < 7) return false
        if ((bytes[0].toInt() and 0xFF) != type) return false
        for (index in VORBIS_MARKER.indices) {
            if (bytes[1 + index] != VORBIS_MARKER[index].code.toByte()) return false
        }
        return true
    }

    fun parseIdentification(bytes: ByteArray, length: Int): Identification {
        if (length < IDENTIFICATION_HEADER_MIN_BYTES || !isHeader(bytes, length, IDENTIFICATION_HEADER_TYPE)) {
            throw DemuxException.MalformedContainer("Vorbis identification 头不完整")
        }
        val channelCount = bytes[11].toInt() and 0xFF
        if (channelCount == 0) {
            throw DemuxException.MalformedContainer("Vorbis 声道数为 0")
        }
        val sampleRateValue = readUInt32Le(bytes, 12)
        if (sampleRateValue <= 0L || sampleRateValue > Int.MAX_VALUE) {
            throw DemuxException.MalformedContainer("Vorbis 采样率非法：$sampleRateValue")
        }
        val bitrateMaximum = readInt32Le(bytes, 16)
        val bitrateNominal = readInt32Le(bytes, 20)
        val bitrateMinimum = readInt32Le(bytes, 24)
        val blockSize = bytes[28].toInt() and 0xFF
        val blockSize0Exp = blockSize and 0x0F
        val blockSize1Exp = (blockSize ushr 4) and 0x0F
        if (blockSize0Exp !in MIN_BLOCK_EXPONENT..MAX_BLOCK_EXPONENT ||
            blockSize1Exp !in MIN_BLOCK_EXPONENT..MAX_BLOCK_EXPONENT ||
            blockSize0Exp > blockSize1Exp
        ) {
            throw DemuxException.MalformedContainer("Vorbis 块长字段非法：0x${blockSize.toString(16)}")
        }
        if ((bytes[29].toInt() and FRAMING_BIT) == 0) {
            throw DemuxException.MalformedContainer("Vorbis identification 缺少 framing 位")
        }
        return Identification(
            sampleRate = sampleRateValue.toInt(),
            channelCount = channelCount,
            blockSize0 = 1 shl blockSize0Exp,
            blockSize1 = 1 shl blockSize1Exp,
            bitrateMaximum = bitrateMaximum,
            bitrateNominal = bitrateNominal,
            bitrateMinimum = bitrateMinimum,
            rawHeader = bytes.copyOfRange(0, length),
        )
    }

    fun validateCommentHeader(bytes: ByteArray, length: Int) {
        if (!isHeader(bytes, length, COMMENT_HEADER_TYPE)) {
            throw DemuxException.MalformedContainer("Vorbis comment 头缺失")
        }
        var offset = 7
        offset = skipLengthPrefixed(bytes, offset, length, "vendor")
        val commentCount = readUInt32LeChecked(bytes, offset, length)
        offset += 4
        if (commentCount > (length - offset).toLong() / 4L) {
            throw DemuxException.MalformedContainer("Vorbis comment 列表长度非法：$commentCount")
        }
        var index = 0L
        while (index < commentCount) {
            offset = skipLengthPrefixed(bytes, offset, length, "comment")
            index++
        }
        if (offset >= length || (bytes[offset].toInt() and FRAMING_BIT) == 0) {
            throw DemuxException.MalformedContainer("Vorbis comment 缺少 framing 位")
        }
    }

    /** 解析 setup 头尾部的模式表，返回每个模式是否使用长块 */
    fun parseSetupModes(bytes: ByteArray, length: Int, channelCount: Int): BooleanArray {
        if (!isHeader(bytes, length, SETUP_HEADER_TYPE)) {
            throw DemuxException.MalformedContainer("Vorbis setup 头缺失")
        }
        val reader = VorbisBitReader(bytes, length)
        reader.skipBits(7L * 8L)
        val codebookCount = reader.readBits(8) + 1
        repeat(codebookCount) { skipCodebook(reader) }
        val timeCount = reader.readBits(6) + 1
        repeat(timeCount) {
            if (reader.readBits(16) != 0) {
                throw DemuxException.MalformedContainer("Vorbis 时间域变换占位项非零")
            }
        }
        skipFloors(reader)
        skipResidues(reader)
        skipMappings(reader, channelCount)
        val modeCount = reader.readBits(6) + 1
        val blockFlags = BooleanArray(modeCount)
        repeat(modeCount) { index ->
            blockFlags[index] = reader.readBit()
            reader.skipBits(16)
            reader.skipBits(16)
            reader.skipBits(8)
        }
        if (!reader.readBit()) {
            throw DemuxException.MalformedContainer("Vorbis setup 模式表后缺少 framing 位")
        }
        return blockFlags
    }

    private fun skipMappings(reader: VorbisBitReader, channelCount: Int) {
        val mappingCount = reader.readBits(6) + 1
        repeat(mappingCount) {
            val mappingType = reader.readBits(16)
            if (mappingType != 0) {
                throw DemuxException.MalformedContainer("Vorbis 不支持的映射类型：$mappingType")
            }
            val submaps = if (reader.readBit()) reader.readBits(4) + 1 else 1
            if (reader.readBit()) {
                val couplingSteps = reader.readBits(8) + 1
                repeat(couplingSteps) {
                    reader.skipBits(iLog(channelCount - 1).toLong())
                    reader.skipBits(iLog(channelCount - 1).toLong())
                }
            }
            if (reader.readBits(2) != 0) {
                throw DemuxException.MalformedContainer("Vorbis 映射保留位非零")
            }
            if (submaps > 1) {
                repeat(channelCount) { reader.skipBits(4) }
            }
            repeat(submaps) {
                reader.skipBits(8)
                reader.skipBits(8)
                reader.skipBits(8)
            }
        }
    }

    private fun skipFloors(reader: VorbisBitReader) {
        val floorCount = reader.readBits(6) + 1
        repeat(floorCount) {
            when (val floorType = reader.readBits(16)) {
                0 -> {
                    reader.skipBits(8)
                    reader.skipBits(16)
                    reader.skipBits(16)
                    reader.skipBits(6)
                    reader.skipBits(8)
                    val bookCount = reader.readBits(4) + 1
                    repeat(bookCount) { reader.skipBits(8) }
                }

                1 -> {
                    val partitions = reader.readBits(5)
                    var maximumClass = -1
                    val partitionClasses = IntArray(partitions)
                    for (index in 0 until partitions) {
                        val value = reader.readBits(4)
                        partitionClasses[index] = value
                        if (value > maximumClass) maximumClass = value
                    }
                    val classDimensions = IntArray(maximumClass + 1)
                    for (index in classDimensions.indices) {
                        classDimensions[index] = reader.readBits(3) + 1
                        val subclasses = reader.readBits(2)
                        if (subclasses > 0) reader.skipBits(8)
                        repeat(1 shl subclasses) { reader.skipBits(8) }
                    }
                    reader.skipBits(2)
                    val rangeBits = reader.readBits(4)
                    var valueCount = 0
                    var k = 0
                    for (index in 0 until partitions) {
                        valueCount += classDimensions[partitionClasses[index]]
                        while (k < valueCount) {
                            reader.skipBits(rangeBits.toLong())
                            k++
                        }
                    }
                }

                else -> throw DemuxException.MalformedContainer("Vorbis 不支持的 floor 类型：$floorType")
            }
        }
    }

    private fun skipResidues(reader: VorbisBitReader) {
        val residueCount = reader.readBits(6) + 1
        repeat(residueCount) {
            val residueType = reader.readBits(16)
            if (residueType > 2) {
                throw DemuxException.MalformedContainer("Vorbis 不支持的 residue 类型：$residueType")
            }
            reader.skipBits(24)
            reader.skipBits(24)
            reader.skipBits(24)
            val classifications = reader.readBits(6) + 1
            reader.skipBits(8)
            val cascade = IntArray(classifications)
            for (index in 0 until classifications) {
                val lowBits = reader.readBits(3)
                val highBits = if (reader.readBit()) reader.readBits(5) else 0
                cascade[index] = highBits * 8 + lowBits
            }
            for (index in 0 until classifications) {
                for (bit in 0 until 8) {
                    if ((cascade[index] and (1 shl bit)) != 0) reader.skipBits(8)
                }
            }
        }
    }

    private fun skipCodebook(reader: VorbisBitReader) {
        if (reader.readBits(24) != 0x564342) {
            throw DemuxException.MalformedContainer("Vorbis codebook 同步字符不匹配")
        }
        val dimensions = reader.readBits(16)
        val entries = reader.readBits(24)
        if (!reader.readBit()) {
            val sparse = reader.readBit()
            var index = 0
            while (index < entries) {
                if (sparse) {
                    if (reader.readBit()) reader.skipBits(5)
                } else {
                    reader.skipBits(5)
                }
                index++
            }
        } else {
            reader.skipBits(5)
            var index = 0
            while (index < entries) {
                val bits = iLog(entries - index)
                index += reader.readBits(bits)
            }
        }
        val lookupType = reader.readBits(4)
        if (lookupType > 2) {
            throw DemuxException.MalformedContainer("Vorbis codebook 查找类型非法：$lookupType")
        }
        if (lookupType == 1 || lookupType == 2) {
            reader.skipBits(32)
            reader.skipBits(32)
            val valueBits = reader.readBits(4) + 1
            reader.skipBits(1)
            val lookupValuesCount: Long = if (lookupType == 1) {
                if (dimensions == 0) {
                    0L
                } else {
                    Math.pow(entries.toDouble(), 1.0 / dimensions.toDouble()).toLong()
                }
            } else {
                entries.toLong() * dimensions.toLong()
            }
            if (lookupValuesCount > Long.MAX_VALUE / valueBits) {
                throw DemuxException.MalformedContainer("Vorbis codebook 查找表长度溢出")
            }
            reader.skipBits(lookupValuesCount * valueBits)
        }
    }

    fun packetBlockSize(
        firstByte: Int,
        modeBlockFlags: BooleanArray,
        blockSize0: Int,
        blockSize1: Int,
    ): Int {
        val modeBits = iLog(modeBlockFlags.size - 1)
        val modeNumber = if (modeBits == 0) {
            0
        } else {
            (firstByte ushr 1) and ((1 shl modeBits) - 1)
        }
        if (modeNumber >= modeBlockFlags.size) {
            throw DemuxException.MalformedContainer("Vorbis 包模式号越界：$modeNumber")
        }
        return if (modeBlockFlags[modeNumber]) blockSize1 else blockSize0
    }

    fun sampleCountInPacket(blockSize: Int, previousBlockSize: Int, seenFirst: Boolean): Long =
        if (seenFirst) ((blockSize + previousBlockSize) / 4).toLong() else 0L

    private fun iLog(value: Int): Int {
        var current = value
        var bits = 0
        while (current > 0) {
            bits++
            current = current ushr 1
        }
        return bits
    }

    private fun skipLengthPrefixed(bytes: ByteArray, offset: Int, limit: Int, what: String): Int {
        val length = readUInt32LeChecked(bytes, offset, limit)
        val payloadStart = offset + 4
        if (length > (limit - payloadStart).toLong()) {
            throw DemuxException.MalformedContainer("Vorbis $what 长度越界：$length")
        }
        return payloadStart + length.toInt()
    }

    private fun readUInt32LeChecked(bytes: ByteArray, offset: Int, limit: Int): Long {
        if (offset + 4 > limit) {
            throw DemuxException.MalformedContainer("Vorbis 头部字段越过末尾")
        }
        return readUInt32Le(bytes, offset)
    }

    private fun readUInt32Le(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)

    private fun readInt32Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}

/** LSB 优先的 Vorbis 位流读取器，越界统一抛容器损坏 */
private class VorbisBitReader(
    private val bytes: ByteArray,
    private val byteLength: Int,
) {
    private var positionBits: Int = 0
    private val totalBits: Long = byteLength.toLong() * 8L

    fun readBit(): Boolean = readBits(1) != 0

    fun readBits(count: Int): Int {
        if (count < 0 || count > 32) {
            throw DemuxException.MalformedContainer("Vorbis 位读取长度非法：$count")
        }
        if (count == 0) return 0
        if (positionBits.toLong() + count > totalBits) {
            throw DemuxException.MalformedContainer("Vorbis setup 位流提前结束")
        }
        var value = 0
        var bitsLeft = count
        var bitPosition = positionBits
        while (bitsLeft > 0) {
            val byteIndex = bitPosition ushr 3
            val bitOffset = bitPosition and 7
            val take = minOf(bitsLeft, 8 - bitOffset)
            val mask = (1 shl take) - 1
            val chunk = (bytes[byteIndex].toInt() ushr bitOffset) and mask
            value = value or (chunk shl (count - bitsLeft))
            bitsLeft -= take
            bitPosition += take
        }
        positionBits = bitPosition
        return value
    }

    fun skipBits(count: Long) {
        if (count < 0L) {
            throw DemuxException.MalformedContainer("Vorbis 位跳过长度非法：$count")
        }
        if (count > totalBits - positionBits) {
            throw DemuxException.MalformedContainer("Vorbis setup 位流提前结束")
        }
        positionBits += count.toInt()
    }
}

/** Ogg Vorbis 流打开：依次解析 identification/comment/setup 头，定位首个音频包 */
internal object OggVorbisStream {

    fun open(
        source: RandomAccessSource,
        reader: OggPacketReader,
        serialNumber: Long,
    ): AudioDemuxer {
        val identification = OggVorbis.parseIdentification(reader.bytes, reader.length)
        if (!reader.next() || !OggVorbis.isHeader(reader.bytes, reader.length, 3)) {
            throw DemuxException.MalformedContainer("Ogg Vorbis 缺少 comment 头")
        }
        OggVorbis.validateCommentHeader(reader.bytes, reader.length)
        if (!reader.next() || !OggVorbis.isHeader(reader.bytes, reader.length, 5)) {
            throw DemuxException.MalformedContainer("Ogg Vorbis 缺少 setup 头")
        }
        val setupHeader = reader.bytes.copyOf(reader.length)
        val modeBlockFlags = OggVorbis.parseSetupModes(
            setupHeader,
            setupHeader.size,
            identification.channelCount,
        )
        val format = VorbisStreamFormat(
            sampleRate = identification.sampleRate,
            channelCount = identification.channelCount,
            blockSize0 = identification.blockSize0,
            blockSize1 = identification.blockSize1,
            bitrateMaximum = identification.bitrateMaximum,
            bitrateNominal = identification.bitrateNominal,
            bitrateMinimum = identification.bitrateMinimum,
            identificationHeader = identification.rawHeader,
            setupHeader = setupHeader,
        )
        var hasAudio = false
        while (reader.next()) {
            if (reader.length <= 0) continue
            if ((reader.bytes[0].toInt() and 0x01) == 0) {
                hasAudio = true
                break
            }
        }
        if (!hasAudio) {
            throw DemuxException.MalformedContainer("Ogg Vorbis 缺少音频包")
        }
        val dataStartOffset = reader.packetStartOffset
        val firstAudioPageOffset = reader.packetStartPageOffset
        val totalGranules = findLastOggGranule(source, serialNumber, firstAudioPageOffset)
            ?: throw DemuxException.MalformedContainer("Ogg Vorbis 缺少有效的末页 granule")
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
        return OggVorbisDemuxer(
            source = source,
            serialNumber = serialNumber,
            info = info,
            format = format,
            modeBlockFlags = modeBlockFlags,
            seekIndex = seekIndex,
            reader = reader,
            dataStartOffset = dataStartOffset,
            firstAudioPageOffset = firstAudioPageOffset,
        )
    }
}

/**
 * Ogg Vorbis 解复用：按块长公式累计每包样本数并交付附加 4 字节小端样本数的包，
 * 头部类包（首字节最低位为 1）跳过；定位从页边界恢复上一包块长以保持时间线连续。
 */
internal class OggVorbisDemuxer(
    private val source: RandomAccessSource,
    private val serialNumber: Long,
    override val info: AudioStreamInfo,
    private val format: VorbisStreamFormat,
    private val modeBlockFlags: BooleanArray,
    override val seekIndex: OggSeekIndex,
    private val reader: OggPacketReader,
    private val dataStartOffset: Long,
    private val firstAudioPageOffset: Long,
) : AudioDemuxer {

    private val pageProbe = OggPageReader(source)
    private var pendingPacket: Boolean = true
    private var currentGranule: Long = 0L
    private var previousBlockSize: Int = 0
    private var seenFirstAudioPacket: Boolean = false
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
            previousBlockSize = 0
            seenFirstAudioPacket = false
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
        if (target.byteOffset <= firstAudioPageOffset) {
            seenFirstAudioPacket = false
            previousBlockSize = 0
        } else {
            seenFirstAudioPacket = true
            previousBlockSize = findPreviousAudioBlockSize(target.byteOffset) ?: format.blockSize0
        }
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
            val firstByte = reader.bytes[0].toInt() and 0xFF
            if ((firstByte and 0x01) != 0) continue

            val blockSize = OggVorbis.packetBlockSize(
                firstByte = firstByte,
                modeBlockFlags = modeBlockFlags,
                blockSize0 = format.blockSize0,
                blockSize1 = format.blockSize1,
            )
            val samples = OggVorbis.sampleCountInPacket(
                blockSize = blockSize,
                previousBlockSize = previousBlockSize,
                seenFirst = seenFirstAudioPacket,
            )
            seenFirstAudioPacket = true
            previousBlockSize = blockSize
            val startGranule = currentGranule
            val endGranule = startGranule + samples
            currentGranule = endGranule
            if (skipTargetGranule >= 0L) {
                if (endGranule < skipTargetGranule) continue
                skipTargetGranule = -1L
            }
            val packetLength = reader.length
            val payloadBytes = packetLength + 4
            require(payload.capacity() >= payloadBytes) {
                "包缓冲容量 ${payload.capacity()} 不足容纳 Vorbis 包（$payloadBytes 字节）"
            }
            payload.clear()
            payload.limit(payloadBytes)
            payload.put(reader.bytes, 0, packetLength)
            payload.put((samples and 0xFFL).toByte())
            payload.put(((samples ushr 8) and 0xFFL).toByte())
            payload.put(((samples ushr 16) and 0xFFL).toByte())
            payload.put(((samples ushr 24) and 0xFFL).toByte())
            payload.flip()
            packet.timeUs = AudioTime.samplesToDurationUs(startGranule, format.sampleRate)
            packet.durationUs = AudioTime.samplesToDurationUs(endGranule, format.sampleRate) -
                packet.timeUs
            packet.isKeyframe = true
            return DemuxRead.Packet
        }
    }

    private fun findPreviousAudioBlockSize(beforeOffset: Long): Int? {
        var bound = beforeOffset
        while (bound > firstAudioPageOffset) {
            if (!pageProbe.findPreviousPage(bound, firstAudioPageOffset, serialNumber)) return null
            val header = pageProbe.header
            var segment = 0
            var bodyPosition = 0
            if (header.isContinued) {
                while (segment < header.segmentCount) {
                    val lace = header.laces[segment]
                    segment++
                    bodyPosition += lace
                    if (lace < 255) break
                }
            }
            var packetStart = 0
            var packetLength = 0
            var lastBlockSize = -1
            while (segment < header.segmentCount) {
                val lace = header.laces[segment]
                segment++
                if (packetLength == 0) packetStart = bodyPosition
                bodyPosition += lace
                packetLength += lace
                if (lace < 255) {
                    if (packetLength > 0) {
                        val firstByte = pageProbe.body[packetStart].toInt() and 0xFF
                        if ((firstByte and 0x01) == 0) {
                            lastBlockSize = OggVorbis.packetBlockSize(
                                firstByte = firstByte,
                                modeBlockFlags = modeBlockFlags,
                                blockSize0 = format.blockSize0,
                                blockSize1 = format.blockSize1,
                            )
                        }
                    }
                    packetLength = 0
                }
            }
            if (lastBlockSize > 0) return lastBlockSize
            if (header.offset >= bound) return null
            bound = header.offset
        }
        return null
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
