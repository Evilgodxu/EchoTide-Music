package com.yichao.evilgodxu.data.music.playback.container.flac

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.ContainerBytes
import com.yichao.evilgodxu.data.music.playback.container.ContainerOpener
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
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
        var position = skipId3v2(source)
        if (position + STREAM_MARKER_BYTES > source.size) return null
        val marker = source.readBytes(position, STREAM_MARKER_BYTES)
        if (!ContainerBytes.matches(marker, 0, STREAM_MARKER)) return null
        position += STREAM_MARKER_BYTES

        var format: FlacStreamFormat? = null
        var seekSampleNumbers: LongArray? = null
        var seekOffsets: LongArray? = null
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
                    val table = parseSeekTable(source.readBytes(bodyStart, length.toInt()))
                    seekSampleNumbers = table.sampleNumbers
                    seekOffsets = table.offsets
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

    private fun skipId3v2(source: RandomAccessSource): Long {
        if (source.size < ID3_HEADER_BYTES) return 0L
        val header = source.readBytes(0L, ID3_HEADER_BYTES)
        if (!ContainerBytes.matches(header, 0, ID3_MAGIC)) return 0L
        val flags = header[5].toInt() and 0xFF
        val size = ((header[6].toInt() and 0x7F) shl 21) or
            ((header[7].toInt() and 0x7F) shl 14) or
            ((header[8].toInt() and 0x7F) shl 7) or
            (header[9].toInt() and 0x7F)
        val footerBytes = if ((flags and ID3_FOOTER_FLAG) != 0) ID3_FOOTER_BYTES else 0
        return ID3_HEADER_BYTES.toLong() + size + footerBytes
    }

    private fun parseStreamInfo(bytes: ByteArray): FlacStreamFormat {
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
            maxBlockSize in MIN_BLOCK_SIZE..MAX_BLOCK_SIZE &&
            minBlockSize in 1..maxBlockSize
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

    private fun parseSeekTable(bytes: ByteArray): SeekTable {
        val pointCount = bytes.size / SEEK_POINT_BYTES
        val sampleNumbers = LongArray(pointCount)
        val offsets = LongArray(pointCount)
        var count = 0
        var index = 0
        while (index < pointCount) {
            val base = index * SEEK_POINT_BYTES
            val sampleNumber = readLongBe(bytes, base)
            if (sampleNumber == PLACEHOLDER_SAMPLE) break
            val offset = readLongBe(bytes, base + 8)
            if (sampleNumber < 0L || offset < 0L) break
            sampleNumbers[count] = sampleNumber
            offsets[count] = offset
            count++
            index++
        }
        return SeekTable(
            sampleNumbers = sampleNumbers.copyOf(count),
            offsets = offsets.copyOf(count),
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
    private const val SEEK_POINT_BYTES = 18
    private const val PLACEHOLDER_SAMPLE = -1L
    private const val SYNC_CODE = 0x3FFE
    private const val TOTAL_SAMPLES_MASK = 0xFFFFFFFFFL
    private const val MAX_SAMPLE_RATE = 655_350
    private const val MAX_CHANNELS = 8
    private const val MIN_BITS_PER_SAMPLE = 4
    private const val MAX_BITS_PER_SAMPLE = 32
    private const val MIN_BLOCK_SIZE = 16
    private const val MAX_BLOCK_SIZE = 65_535
    private const val ID3_MAGIC = "ID3"
    private const val ID3_HEADER_BYTES = 10
    private const val ID3_FOOTER_BYTES = 10L
    private const val ID3_FOOTER_FLAG = 0x10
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
        val nextOffset = if (searchFrom < source.size) {
            scanner.findNext(searchFrom, source.size, nextHeader)
        } else {
            -1L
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
