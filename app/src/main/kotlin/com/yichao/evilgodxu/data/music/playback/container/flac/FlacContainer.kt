package com.yichao.evilgodxu.data.music.playback.container.flac

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.ContainerBytes
import com.yichao.evilgodxu.data.music.playback.container.ContainerOpener
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.Id3v2
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import com.yichao.evilgodxu.data.music.playback.container.UnseekableIndex
import com.yichao.evilgodxu.data.music.playback.container.readFully
import com.yichao.evilgodxu.data.music.playback.container.readBytes

/**
 * 原生 FLAC 容器探测与打开。
 *
 * 只解析播放所需的 STREAMINFO、SEEKTABLE 与帧结构，跳过 ID3v2 标签、Vorbis 注释、
 * 图片与填充块。帧按「从本帧头到下一个有效帧头」整帧交付，帧头定位与校验不复制载荷。
 */
internal object FlacContainer : ContainerOpener {

    override fun open(source: RandomAccessSource): AudioDemuxer? {
        var position = Id3v2.skipTags(source)
        if (position + STREAM_MARKER_BYTES > source.size) return null
        val marker = source.readBytes(position, STREAM_MARKER_BYTES)
        if (!ContainerBytes.matches(marker, 0, STREAM_MARKER)) return null
        position += STREAM_MARKER_BYTES

        var format: FlacStreamFormat? = null
        var seekSampleNumbers: LongArray? = null
        var seekOffsets: LongArray? = null
        var seenSeekTable = false
        var seenComment = false
        var lastMetadataBlock = false
        while (!lastMetadataBlock) {
            if (source.size - position < METADATA_HEADER_BYTES) {
                throw DemuxException.MalformedContainer("FLAC 元数据块头越过末尾：偏移 $position")
            }
            val header = source.readBytes(position, METADATA_HEADER_BYTES)
            lastMetadataBlock = (header[0].toInt() and 0x80) != 0
            val type = header[0].toInt() and 0x7F
            val length = ((header[1].toLong() and 0xFF) shl 16) or
                ((header[2].toLong() and 0xFF) shl 8) or
                (header[3].toLong() and 0xFF)
            val bodyStart = position + METADATA_HEADER_BYTES
            if (length > source.size - bodyStart) {
                throw DemuxException.MalformedContainer("FLAC 元数据块越过末尾：类型 $type，长度 $length")
            }
            if (type == METADATA_TYPE_FORBIDDEN) {
                throw DemuxException.MalformedContainer("FLAC 元数据块类型 127 被禁用")
            }
            when (type) {
                TYPE_STREAMINFO -> {
                    if (format != null) {
                        throw DemuxException.MalformedContainer("FLAC 出现重复 STREAMINFO")
                    }
                    if (length != STREAMINFO_BYTES) {
                        throw DemuxException.MalformedContainer("STREAMINFO 长度非法：$length")
                    }
                    format = parseStreamInfo(source.readBytes(bodyStart, STREAMINFO_BYTES.toInt()))
                }

                TYPE_SEEK_TABLE -> {
                    if (format == null) {
                        throw DemuxException.MalformedContainer("FLAC 元数据块顺序非法：STREAMINFO 不在首位")
                    }
                    if (seenSeekTable) {
                        throw DemuxException.MalformedContainer("FLAC 出现重复 SEEKTABLE")
                    }
                    seenSeekTable = true
                    val table = parseSeekTable(source.readBytes(bodyStart, length.toInt()), checkNotNull(format).totalSamples)
                    seekSampleNumbers = table.sampleNumbers
                    seekOffsets = table.offsets
                }

                TYPE_VORBIS_COMMENT -> {
                    if (format == null) {
                        throw DemuxException.MalformedContainer("FLAC 元数据块顺序非法：STREAMINFO 不在首位")
                    }
                    if (seenComment) {
                        throw DemuxException.MalformedContainer("FLAC 出现重复 VORBIS_COMMENT")
                    }
                    seenComment = true
                }

                else -> {
                    if (format == null) {
                        throw DemuxException.MalformedContainer("FLAC 元数据块顺序非法：STREAMINFO 不在首位")
                    }
                }
            }
            position = bodyStart + length
        }
        val flacFormat = format ?: throw DemuxException.MalformedContainer("FLAC 缺少 STREAMINFO")
        val firstFrameOffset = position
        if (source.size - firstFrameOffset < FlacFrameScanner.MIN_FRAME_HEADER_BYTES) {
            throw DemuxException.MalformedContainer("FLAC 缺少音频帧")
        }
        val markerBytes = source.readBytes(firstFrameOffset, 2)
        val frameStartMarker = ((markerBytes[0].toInt() and 0xFF) shl 8) or
            (markerBytes[1].toInt() and 0xFF)
        if ((frameStartMarker ushr 2) != SYNC_CODE || (frameStartMarker and 0x02) != 0) {
            throw DemuxException.MalformedContainer("FLAC 首帧同步码无效：0x${frameStartMarker.toString(16)}")
        }
        val scanner = FlacFrameScanner(source, flacFormat, frameStartMarker)
        val firstHeader = FlacFrameHeader()
        if (!scanner.readHeaderAt(firstFrameOffset, firstHeader)) {
            throw DemuxException.MalformedContainer("FLAC 首帧帧头校验失败")
        }
        if (firstHeader.firstSampleNumber != 0L) {
            throw DemuxException.MalformedContainer(
                "FLAC 首帧编码编号非法：起始样本 ${firstHeader.firstSampleNumber}",
            )
        }
        validateSeekPoints(scanner, firstFrameOffset, source.size, seekSampleNumbers, seekOffsets)
        val durationUs = flacFormat.durationUs
        val info = AudioStreamInfo(
            format = flacFormat,
            dataStartOffset = firstFrameOffset,
            dataLengthBytes = source.size - firstFrameOffset,
            durationUs = durationUs,
        )
        val seekIndex: SeekIndex = when {
            seekSampleNumbers != null && seekSampleNumbers.isNotEmpty() -> FlacSeekTableIndex(
                firstFrameOffset = firstFrameOffset,
                sampleNumbers = seekSampleNumbers,
                offsets = checkNotNull(seekOffsets),
                format = flacFormat,
            )

            flacFormat.totalSamples > 0L -> FlacFrameIndex(
                firstFrameOffset = firstFrameOffset,
                sourceSize = source.size,
                format = flacFormat,
                scanner = scanner,
            )

            else -> UnseekableIndex(firstFrameOffset)
        }
        return FlacDemuxer(
            source = source,
            info = info,
            format = flacFormat,
            seekIndex = seekIndex,
            scanner = scanner,
            firstFrameOffset = firstFrameOffset,
            firstHeader = firstHeader,
        )
    }

    internal fun parseStreamInfo(bytes: ByteArray): FlacStreamFormat {
        val minBlockSize = readU16be(bytes, 0)
        val maxBlockSize = readU16be(bytes, 2)
        val minFrameSize = readU24be(bytes, 4)
        val maxFrameSize = readU24be(bytes, 7)
        val packed = readLongBe(bytes, 10)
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
                "STREAMINFO 参数非法：采样率 $sampleRate，声道 $channelCount，" +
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

    private fun parseSeekTable(bytes: ByteArray, totalSamples: Long): SeekTable {
        if (bytes.size % SEEK_POINT_BYTES != 0) {
            throw DemuxException.MalformedContainer("SEEKTABLE 长度不是 18 的倍数：${bytes.size}")
        }
        val pointCount = bytes.size / SEEK_POINT_BYTES
        val sampleNumbers = LongArray(pointCount)
        val offsets = LongArray(pointCount)
        var count = 0
        var previousSample = -1L
        var placeholderSeen = false
        for (index in 0 until pointCount) {
            val base = index * SEEK_POINT_BYTES
            val sampleNumber = readLongBe(bytes, base)
            val offset = readLongBe(bytes, base + 8)
            if (sampleNumber == PLACEHOLDER_SAMPLE) {
                placeholderSeen = true
                continue
            }
            if (sampleNumber < 0L) {
                throw DemuxException.MalformedContainer("SEEKTABLE 样本号非法：$sampleNumber")
            }
            if (placeholderSeen) {
                throw DemuxException.MalformedContainer("SEEKTABLE 占位点之后出现有效寻道点")
            }
            if (previousSample >= 0L && sampleNumber <= previousSample) {
                throw DemuxException.MalformedContainer("SEEKTABLE 样本号未严格递增：$sampleNumber")
            }
            if (sampleNumber > MAX_CODED_NUMBER || (totalSamples > 0L && sampleNumber >= totalSamples)) {
                throw DemuxException.MalformedContainer("SEEKTABLE 样本号越界：$sampleNumber")
            }
            if (offset < 0L) {
                throw DemuxException.MalformedContainer("SEEKTABLE 偏移非法：$offset")
            }
            sampleNumbers[count] = sampleNumber
            offsets[count] = offset
            count++
            previousSample = sampleNumber
        }
        return SeekTable(
            sampleNumbers = sampleNumbers.copyOf(count),
            offsets = offsets.copyOf(count),
        )
    }

    private fun validateSeekPoints(
        scanner: FlacFrameScanner,
        firstFrameOffset: Long,
        sourceSize: Long,
        sampleNumbers: LongArray?,
        offsets: LongArray?,
    ) {
        if (sampleNumbers == null || offsets == null) return
        val header = FlacFrameHeader()
        for (index in sampleNumbers.indices) {
            val offset = offsets[index]
            if (offset >= sourceSize - firstFrameOffset) {
                throw DemuxException.MalformedContainer("SEEKTABLE 偏移越界：$offset")
            }
            val frameOffset = firstFrameOffset + offset
            if (!scanner.readHeaderAt(frameOffset, header)) {
                throw DemuxException.MalformedContainer("SEEKTABLE 指向无效帧头：偏移 $offset")
            }
            if (header.firstSampleNumber != sampleNumbers[index]) {
                throw DemuxException.MalformedContainer(
                    "SEEKTABLE 样本号与目标帧不符：${sampleNumbers[index]} != ${header.firstSampleNumber}",
                )
            }
        }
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

    private class SeekTable(
        val sampleNumbers: LongArray,
        val offsets: LongArray,
    )

    private const val STREAM_MARKER = "fLaC"
    private const val STREAM_MARKER_BYTES = 4
    private const val METADATA_HEADER_BYTES = 4
    private const val STREAMINFO_BYTES = 34L
    private const val TYPE_STREAMINFO = 0
    private const val TYPE_SEEK_TABLE = 3
    private const val TYPE_VORBIS_COMMENT = 4
    private const val METADATA_TYPE_FORBIDDEN = 127
    private const val SEEK_POINT_BYTES = 18
    private const val PLACEHOLDER_SAMPLE = -1L
    private const val SYNC_CODE = 0x3FFE
    private const val TOTAL_SAMPLES_MASK = 0xFFFFFFFFFL
    private const val MAX_CODED_NUMBER = 0xFFFFFFFFFL
    private const val MAX_SAMPLE_RATE = 1_048_575
    private const val MAX_CHANNELS = 8
    private const val MIN_BITS_PER_SAMPLE = 4
    private const val MAX_BITS_PER_SAMPLE = 32
    private const val MIN_BLOCK_SIZE = 16
    private const val MAX_BLOCK_SIZE = 65_535
}

/** FLAC 解复用：按帧头边界整帧交付，定位后从目标帧继续读 */
internal class FlacDemuxer(
    private val source: RandomAccessSource,
    override val info: AudioStreamInfo,
    private val format: FlacStreamFormat,
    override val seekIndex: SeekIndex,
    private val scanner: FlacFrameScanner,
    private val firstFrameOffset: Long,
    firstHeader: FlacFrameHeader,
) : AudioDemuxer {

    private val minGap: Long = maxOf(
        format.minFrameSize,
        FlacFrameScanner.MIN_FRAME_HEADER_BYTES,
    ).toLong()
    private var currentHeader: FlacFrameHeader = firstHeader
    private var nextHeader: FlacFrameHeader = FlacFrameHeader()
    private var frameOffset: Long = firstFrameOffset
    private var finished: Boolean = false

    override fun seek(timeUs: Long): SeekTarget {
        val target = seekIndex.resolve(timeUs)
        if (!seekIndex.isSeekable) {
            loadFrameAt(firstFrameOffset)
            return target
        }
        if (target.byteOffset >= source.size) {
            frameOffset = target.byteOffset
            finished = true
            return target
        }
        loadFrameAt(target.byteOffset)
        return target
    }

    override fun read(packet: PacketBuffer): DemuxRead {
        val payload = packet.payload
        if (finished) {
            payload.clear()
            payload.limit(0)
            return DemuxRead.EndOfStream
        }
        val searchFrom = frameOffset + minGap
        var nextOffset = -1L
        if (searchFrom < source.size) {
            var search = searchFrom
            while (search < source.size) {
                val candidate = scanner.findNext(search, source.size, nextHeader)
                if (candidate < 0L) break
                // 编码编号必须严格递增，否则无法作为下一帧边界与定位依据
                if (nextHeader.firstSampleNumber > currentHeader.firstSampleNumber) {
                    nextOffset = candidate
                    break
                }
                search = candidate + 1
            }
        }
        val frameEnd = if (nextOffset >= 0L) nextOffset else source.size
        val frameBytes = frameEnd - frameOffset
        if (frameBytes <= 0L || frameBytes > Int.MAX_VALUE) {
            throw DemuxException.MalformedContainer("FLAC 帧长度非法：$frameBytes")
        }
        val length = frameBytes.toInt()
        require(payload.capacity() >= length) {
            "包缓冲容量 ${payload.capacity()} 不足容纳 FLAC 帧（$length 字节）"
        }
        payload.clear()
        payload.limit(length)
        source.readFully(frameOffset, payload, length)
        payload.flip()

        val startUs = AudioTime.samplesToDurationUs(currentHeader.firstSampleNumber, format.sampleRate)
        val endUs = AudioTime.samplesToDurationUs(
            currentHeader.firstSampleNumber + currentHeader.blockSizeSamples,
            format.sampleRate,
        )
        packet.timeUs = startUs
        packet.durationUs = endUs - startUs
        packet.isKeyframe = true
        if (nextOffset >= 0L) {
            frameOffset = nextOffset
            val recycled = currentHeader
            currentHeader = nextHeader
            nextHeader = recycled
        } else {
            finished = true
        }
        return DemuxRead.Packet
    }

    private fun loadFrameAt(offset: Long) {
        if (!scanner.readHeaderAt(offset, currentHeader)) {
            throw DemuxException.MalformedContainer("FLAC 定位到无效帧头：偏移 $offset")
        }
        frameOffset = offset
        finished = false
    }

    override fun close() {
        source.close()
    }
}
