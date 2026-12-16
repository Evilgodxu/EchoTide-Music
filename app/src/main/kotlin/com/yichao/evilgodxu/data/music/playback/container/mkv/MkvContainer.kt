package com.yichao.evilgodxu.data.music.playback.container.mkv

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.ContainerOpener
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.OpusStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.UnseekableIndex
import com.yichao.evilgodxu.data.music.playback.container.readBytes

/**
 * Matroska（MKV/MKA/MKS/MK3D）与 WebM 容器探测与打开。
 *
 * 在源中定位 EBML 头后顺序扫描 Segment 一级子元素，解析 Info/Tracks/Cues 并取首条音频轨；
 * 编码映射与块解复用在 [MkvCodec]、[MkvDemuxer] 中完成，未知编码返回 null 交由下一个容器。
 */
internal object MkvContainer : ContainerOpener {

    private const val SNIFF_SEARCH_BYTES = 1024
    private const val EBML_ID_BYTES = 4
    private const val MAX_EBML_HEADER_BYTES = 1L shl 20
    private const val MAX_METADATA_BYTES = 64L shl 20
    private const val DEFAULT_TIMESTAMP_SCALE_NS = 1_000_000L
    private const val NANOS_PER_SECOND = 1_000_000_000.0
    private const val DOC_TYPE_MATROSKA = "matroska"
    private const val DOC_TYPE_WEBM = "webm"

    internal class MkvInfo(
        val timecodeScaleNs: Long,
        val durationUs: Long?,
    )

    internal class FirstAudioSample(
        val payloadOffset: Long,
        val payloadSize: Int,
        val prefix: ByteArray,
    )

    override fun open(source: RandomAccessSource): AudioDemuxer? {
        val ebmlOffset = locateEbmlHeader(source) ?: return null
        val headCursor = EbmlSource(source)
        headCursor.position = ebmlOffset
        val ebmlHeader = headCursor.readHeader() ?: return null
        if (ebmlHeader.id != MkvId.EBML || ebmlHeader.isUnknownSize) return null
        val ebmlEnd = ebmlHeader.contentStart + ebmlHeader.size
        if (ebmlHeader.size > MAX_EBML_HEADER_BYTES || ebmlEnd > source.size) return null
        if (parseDocType(source, ebmlHeader) == null) return null

        val segmentHeader = nextSegmentHeader(source, ebmlEnd)
            ?: throw DemuxException.MalformedContainer("EBML 头后缺少 Segment")
        if (segmentHeader.id != MkvId.SEGMENT) {
            throw DemuxException.MalformedContainer(
                "EBML 头后首元素不是 Segment：0x${segmentHeader.id.toString(16)}",
            )
        }
        val segmentContentPosition = segmentHeader.contentStart
        val segmentEnd = if (segmentHeader.isUnknownSize) {
            source.size
        } else {
            minOf(segmentHeader.contentEnd, source.size)
        }

        val scanner = EbmlSource(source)
        scanner.position = segmentContentPosition
        var info: MkvInfo? = null
        var audioTrack: MkvTrackInfo? = null
        var tracksElementSeen = false
        var cues: List<MkvRawCue> = emptyList()
        var cuesSeen = false
        var firstClusterOffset = -1L
        while (scanner.position < segmentEnd) {
            if (segmentEnd - scanner.position < 2L) break
            val elementStart = scanner.position
            val header = scanner.readHeader() ?: break
            when (header.id) {
                MkvId.INFO -> {
                    if (info == null) {
                        val bytes = readMetadata(source, header, segmentEnd, "Info")
                        info = parseInfo(bytes)
                    }
                    scanner.position = advancePast(scanner, header, segmentEnd)
                }

                MkvId.TRACKS -> {
                    tracksElementSeen = true
                    if (audioTrack == null) {
                        val bytes = readMetadata(source, header, segmentEnd, "Tracks")
                        audioTrack = MkvTrackParser.parseFirstAudioTrack(bytes, 0, bytes.size)
                        if (audioTrack == null) return null
                    }
                    scanner.position = advancePast(scanner, header, segmentEnd)
                }

                MkvId.CUES -> {
                    if (!cuesSeen) {
                        cuesSeen = true
                        val bytes = readMetadata(source, header, segmentEnd, "Cues")
                        cues = MkvCues.parse(bytes, 0, bytes.size)
                    }
                    scanner.position = advancePast(scanner, header, segmentEnd)
                }

                MkvId.CLUSTER -> {
                    if (firstClusterOffset < 0L) firstClusterOffset = elementStart
                    scanner.position = advancePast(scanner, header, segmentEnd)
                }

                else -> scanner.position = advancePast(scanner, header, segmentEnd)
            }
            if (info != null && audioTrack != null && cuesSeen && firstClusterOffset >= 0L) break
        }
        val parsedInfo = info ?: throw DemuxException.MalformedContainer("Matroska 缺少 Info")
        if (audioTrack == null) {
            if (!tracksElementSeen) throw DemuxException.MalformedContainer("Matroska 缺少 Tracks")
            return null
        }
        if (firstClusterOffset < 0L) throw DemuxException.MalformedContainer("Matroska 缺少 Cluster")
        if (audioTrack.encrypted) {
            throw DemuxException.UnsupportedContainer("Matroska 音轨使用了加密内容编码")
        }
        if (audioTrack.compressed) {
            throw DemuxException.UnsupportedContainer("Matroska 音轨使用了压缩内容编码")
        }
        if (!MkvCodec.isSupported(audioTrack.codecId)) return null

        val firstSample = findFirstAudioSample(source, firstClusterOffset, audioTrack.trackNumber)
        val format = MkvCodec.parseFormat(audioTrack, firstSample.prefix) ?: return null
        val durationUs = parsedInfo.durationUs
        val streamInfo = AudioStreamInfo(
            format = format,
            dataStartOffset = firstSample.payloadOffset,
            dataLengthBytes = source.size - firstSample.payloadOffset,
            durationUs = durationUs,
            encoderDelaySamples = encoderDelaySamples(audioTrack, format),
            encoderPaddingSamples = 0,
        )
        val seekIndex = buildSeekIndex(
            cues = cues,
            trackNumber = audioTrack.trackNumber,
            timecodeScaleNs = parsedInfo.timecodeScaleNs,
            segmentContentPosition = segmentContentPosition,
            durationUs = durationUs,
            firstClusterOffset = firstClusterOffset,
        )
        return MkvDemuxer(
            source = source,
            info = streamInfo,
            trackNumber = audioTrack.trackNumber,
            timecodeScaleNs = parsedInfo.timecodeScaleNs,
            defaultSampleDurationNs = audioTrack.defaultDurationNs,
            firstClusterOffset = firstClusterOffset,
            seekIndex = seekIndex,
        )
    }

    /** 与 Media3 Sniffer 一致：在前 1024 字节内找 EBML 标识，且头长度字段合法、头后有剩余数据 */
    private fun locateEbmlHeader(source: RandomAccessSource): Long? {
        val searchLength = minOf(source.size, SNIFF_SEARCH_BYTES.toLong()).toInt()
        if (searchLength < EBML_ID_BYTES + 1) return null
        val bytes = source.readBytes(0L, searchLength)
        for (index in 0..searchLength - EBML_ID_BYTES) {
            if (bytes[index] != EBML_ID_0 || bytes[index + 1] != EBML_ID_1 ||
                bytes[index + 2] != EBML_ID_2 || bytes[index + 3] != EBML_ID_3
            ) {
                continue
            }
            val sizeOffset = index.toLong() + EBML_ID_BYTES
            if (sizeOffset >= source.size) return null
            val firstSizeByte = bytes[sizeOffset.toInt()].toInt() and 0xFF
            val sizeLength = vintLength(firstSizeByte)
            if (sizeLength == 0 || sizeLength > 8 || sizeOffset + sizeLength > source.size) return null
            val tail = source.readBytes(sizeOffset, sizeLength)
            val markerMask = 0x80 ushr (sizeLength - 1)
            var sizeValue = (tail[0].toInt() and markerMask.inv()).toLong()
            for (part in 1 until sizeLength) sizeValue = (sizeValue shl 8) or (tail[part].toLong() and 0xFF)
            val allOnes = (1L shl (7 * sizeLength)) - 1L
            if (sizeValue == allOnes) return null
            val headerContentStart = sizeOffset + sizeLength
            if (headerContentStart + sizeValue >= source.size) return null
            return index.toLong()
        }
        return null
    }

    /** 解析 EBML 头并返回 DocType；非 matroska/webm 返回 null，版本不支持判损坏容器 */
    private fun parseDocType(source: RandomAccessSource, header: EbmlHeader): String? {
        val bytes = source.readBytes(header.contentStart, header.size.toInt())
        val cursor = EbmlCursor(bytes)
        var docType: String? = null
        while (cursor.position < bytes.size) {
            val child = cursor.readHeader()
            when (child.id) {
                MkvId.EBML_READ_VERSION -> {
                    val version = cursor.readUInt(child)
                    if (version != 1L) {
                        ebmlMalformed("EBMLReadVersion $version 不受支持")
                    }
                }

                MkvId.DOC_TYPE -> docType = cursor.readString(child)
                MkvId.DOC_TYPE_READ_VERSION -> {
                    val version = cursor.readUInt(child)
                    if (version < 1L || version > 2L) {
                        ebmlMalformed("DocTypeReadVersion $version 不受支持")
                    }
                }
            }
            cursor.position = child.contentEnd
        }
        if (docType != DOC_TYPE_MATROSKA && docType != DOC_TYPE_WEBM) return null
        return docType
    }

    /** 取 EBML 头之后的下一个元素头，跳过顶层 Void 与 CRC-32 */
    private fun nextSegmentHeader(source: RandomAccessSource, start: Long): EbmlHeader? {
        val cursor = EbmlSource(source)
        cursor.position = start
        while (cursor.position < source.size) {
            val header = cursor.readHeader() ?: return null
            if (header.id == MkvId.VOID || header.id == MkvId.CRC32) {
                if (header.isUnknownSize) ebmlMalformed("顶层 ${hexId(header.id)} 长度未知")
                val end = header.contentStart + header.size
                if (end > source.size) return null
                cursor.position = end
                continue
            }
            return header
        }
        return null
    }

    private fun readMetadata(
        source: RandomAccessSource,
        header: EbmlHeader,
        segmentEnd: Long,
        name: String,
    ): ByteArray {
        if (header.isUnknownSize) ebmlMalformed("Matroska $name 长度未知")
        val end = header.contentStart + header.size
        if (end > segmentEnd || end > source.size) ebmlMalformed("Matroska $name 越过 Segment 末尾")
        if (header.size > MAX_METADATA_BYTES) ebmlMalformed("Matroska $name 过大：${header.size}")
        return source.readBytes(header.contentStart, header.size.toInt())
    }

    /** 跳过整个元素；未知长度母元素（如流式 Cluster）按一级子元素 ID 定界 */
    private fun advancePast(cursor: EbmlSource, header: EbmlHeader, segmentEnd: Long): Long {
        if (!header.isUnknownSize) {
            val end = header.contentStart + header.size
            return if (end > segmentEnd || end < header.contentStart) segmentEnd else end
        }
        var position = header.contentStart
        while (position < segmentEnd) {
            cursor.position = position
            val child = cursor.readHeader() ?: return segmentEnd
            if (MkvId.isLevel1(child.id)) return child.headerStart
            if (child.isUnknownSize) {
                position = advancePast(cursor, child, segmentEnd)
            } else {
                val end = child.contentStart + child.size
                position = if (end > segmentEnd) segmentEnd else end
            }
        }
        return segmentEnd
    }

    private fun parseInfo(data: ByteArray): MkvInfo {
        var scaleNs = DEFAULT_TIMESTAMP_SCALE_NS
        var durationTicks: Double? = null
        val cursor = EbmlCursor(data)
        while (cursor.position < data.size) {
            val header = cursor.readHeader()
            when (header.id) {
                MkvId.TIMECODE_SCALE -> {
                    val value = cursor.readUInt(header)
                    if (value <= 0L) ebmlMalformed("Matroska TimestampScale 非法：$value")
                    scaleNs = value
                }

                MkvId.DURATION -> durationTicks = cursor.readFloat(header)
            }
            cursor.position = header.contentEnd
        }
        val durationUs = durationTicks?.let { ticks ->
            if (ticks.isNaN() || ticks.isInfinite() || ticks < 0.0) {
                ebmlMalformed("Matroska Duration 非法：$ticks")
            }
            scaleTicksToUs(ticks.toLong(), scaleNs)
        }
        return MkvInfo(scaleNs, durationUs)
    }

    private fun buildSeekIndex(
        cues: List<MkvRawCue>,
        trackNumber: Long,
        timecodeScaleNs: Long,
        segmentContentPosition: Long,
        durationUs: Long?,
        firstClusterOffset: Long,
    ): SeekIndex {
        if (durationUs == null || cues.isEmpty()) return UnseekableIndex(firstClusterOffset)
        val trackCues = cues.filter { it.trackNumber == trackNumber }
        if (trackCues.isEmpty()) return UnseekableIndex(firstClusterOffset)
        val sorted = trackCues.sortedBy { it.timecode }
        val timesUs = LongArray(sorted.size) { scaleTicksToUs(sorted[it].timecode, timecodeScaleNs) }
        val offsets = LongArray(sorted.size) { segmentContentPosition + sorted[it].clusterPosition }
        return MkvSeekIndex(timesUs, offsets, durationUs)
    }

    private fun encoderDelaySamples(track: MkvTrackInfo, format: AudioStreamFormat): Int {
        val delayNs = track.codecDelayNs
        if (delayNs > 0L) {
            val samples = delayNs.toDouble() * format.sampleRate / NANOS_PER_SECOND
            return (samples + 0.5).toLong().coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        }
        if (format is OpusStreamFormat) return format.preSkipSamples
        return 0
    }

    /** 从首个 Cluster 起找第一条属于目标轨的音频样本，供 dataStartOffset 与 MPEG 帧头识别使用 */
    private fun findFirstAudioSample(
        source: RandomAccessSource,
        startOffset: Long,
        trackNumber: Long,
    ): FirstAudioSample {
        val cursor = EbmlSource(source)
        cursor.position = startOffset
        val blockHeader = MkvBlockHeader()
        var inCluster = false
        var clusterEnd = Long.MAX_VALUE
        while (cursor.position < source.size) {
            if (inCluster && cursor.position >= clusterEnd) inCluster = false
            val elementStart = cursor.position
            val header = cursor.readHeader() ?: break
            if (inCluster && MkvId.isLevel1(header.id)) {
                inCluster = false
                cursor.position = elementStart
                continue
            }
            if (!inCluster) {
                if (header.id == MkvId.CLUSTER) {
                    inCluster = true
                    clusterEnd = if (header.isUnknownSize) {
                        Long.MAX_VALUE
                    } else {
                        minOf(header.contentEnd, source.size)
                    }
                    continue
                }
                if (header.isUnknownSize) break
                val end = header.contentStart + header.size
                if (end > source.size) break
                cursor.position = end
                continue
            }
            if (header.isUnknownSize) break
            val contentEnd = header.contentStart + header.size
            if (contentEnd > source.size) break
            val found = when (header.id) {
                MkvId.SIMPLE_BLOCK -> sampleFromBlock(
                    source, cursor, header.contentStart, header.size, trackNumber, blockHeader,
                )

                MkvId.BLOCK_GROUP -> sampleFromBlockGroup(source, cursor, header, trackNumber, blockHeader)
                else -> null
            }
            if (found != null) return found
            cursor.position = contentEnd
        }
        ebmlMalformed("Matroska 缺少可交付的音频样本")
    }

    private fun sampleFromBlockGroup(
        source: RandomAccessSource,
        cursor: EbmlSource,
        group: EbmlHeader,
        trackNumber: Long,
        blockHeader: MkvBlockHeader,
    ): FirstAudioSample? {
        val groupEnd = group.contentStart + group.size
        cursor.position = group.contentStart
        while (cursor.position < groupEnd) {
            val child = cursor.readHeader() ?: ebmlMalformed("BlockGroup 子元素截断")
            if (child.isUnknownSize || child.contentStart + child.size > groupEnd) {
                ebmlMalformed("BlockGroup 子元素越界")
            }
            if (child.id == MkvId.BLOCK) {
                val sample = sampleFromBlock(
                    source, cursor, child.contentStart, child.size, trackNumber, blockHeader,
                )
                if (sample != null) return sample
            }
            cursor.position = child.contentStart + child.size
        }
        return null
    }

    private fun sampleFromBlock(
        source: RandomAccessSource,
        cursor: EbmlSource,
        contentStart: Long,
        contentSize: Long,
        trackNumber: Long,
        blockHeader: MkvBlockHeader,
    ): FirstAudioSample? {
        if (contentSize > Int.MAX_VALUE) ebmlMalformed("Matroska 块过大：$contentSize")
        if (!MkvBlockParser.parse(cursor, contentStart, contentSize.toInt(), trackNumber, blockHeader)) return null
        val size = blockHeader.sampleSizes[0]
        if (blockHeader.sampleCount <= 0 || size <= 0) return null
        val payloadOffset = contentStart + blockHeader.headerSize
        if (payloadOffset + size > source.size) return null
        val prefixLength = minOf(MPEG_HEADER_PROBE_BYTES, size)
        val prefix = source.readBytes(payloadOffset, prefixLength)
        return FirstAudioSample(payloadOffset, size, prefix)
    }

    private fun hexId(id: Int): String = "0x${id.toString(16)}"

    private const val MPEG_HEADER_PROBE_BYTES = 4
    private const val EBML_ID_0 = 0x1A.toByte()
    private const val EBML_ID_1 = 0x45.toByte()
    private const val EBML_ID_2 = 0xDF.toByte()
    private const val EBML_ID_3 = 0xA3.toByte()
}