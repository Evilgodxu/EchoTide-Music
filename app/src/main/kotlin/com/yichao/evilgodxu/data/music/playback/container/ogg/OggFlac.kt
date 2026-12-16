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
    private const val MAPPING_HEADER_MIN_BYTES = 51
    private const val FLAC_MARKER = "FLAC"
    private const val STREAM_MARKER = "fLaC"
    private const val STREAMINFO_BLOCK_TYPE = 0
    private const val STREAMINFO_BYTES = 34
    private const val MAX_SAMPLE_RATE = 655_350
    private const val MAX_CHANNELS = 8
    private const val MIN_BITS_PER_SAMPLE = 4
    private const val MAX_BITS_PER_SAMPLE = 32
    private const val MIN_BLOCK_SIZE = 16
    private const val MAX_BLOCK_SIZE = 65_535
    private const val TOTAL_SAMPLES_MASK = 0xFFFFFFFFFL

    fun isMappingHeader(bytes: ByteArray, length: Int): Boolean {
        if (length < 5) return false
        if ((bytes[0].toInt() and 0xFF) != MAPPING_MARKER) return false
        for (index in FLAC_MARKER.indices) {
            if (bytes[1 + index] != FLAC_MARKER[index].code.toByte()) return false
        }
        return true
    }

    fun parseMappingHeader(bytes: ByteArray, length: Int): FlacStreamFormat {
        if (length < MAPPING_HEADER_MIN_BYTES || !isMappingHeader(bytes, length)) {
            throw DemuxException.MalformedContainer("Ogg FLAC 映射头不完整")
        }
        if ((bytes[5].toInt() and 0xFF) != 1) {
            throw DemuxException.MalformedContainer(
                "Ogg FLAC 映射版本不受支持：${bytes[5].toInt() and 0xFF}",
            )
        }
        for (index in STREAM_MARKER.indices) {
            if (bytes[9 + index] != STREAM_MARKER[index].code.toByte()) {
                throw DemuxException.MalformedContainer("Ogg FLAC 映射头缺少 fLaC 标记")
            }
        }
        val blockType = bytes[13].toInt() and 0x7F
        val blockLength = readU24be(bytes, 14)
        if (blockType != STREAMINFO_BLOCK_TYPE || blockLength != STREAMINFO_BYTES) {
            throw DemuxException.MalformedContainer(
                "Ogg FLAC 映射头首个元数据块不是 STREAMINFO：type=$blockType length=$blockLength",
            )
        }
        return parseStreamInfo(bytes, 17)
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
            maxBlockSize in MIN_BLOCK_SIZE..MAX_BLOCK_SIZE &&
            minBlockSize in 1..maxBlockSize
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
        val format = OggFlac.parseMappingHeader(reader.bytes, reader.length)
        var hasAudio = false
        while (reader.next()) {
            if (reader.length <= 0) continue
            if ((reader.bytes[0].toInt() and 0xFF) == 0xFF) {
                hasAudio = true
                break
            }
        }
        if (!hasAudio) {
            throw DemuxException.MalformedContainer("Ogg FLAC 缺少音频帧")
        }
        val dataStartOffset = reader.packetStartOffset
        val firstAudioPageOffset = reader.packetStartPageOffset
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
