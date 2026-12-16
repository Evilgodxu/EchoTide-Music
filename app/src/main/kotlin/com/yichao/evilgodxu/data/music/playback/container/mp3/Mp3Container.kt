package com.yichao.evilgodxu.data.music.playback.container.mp3

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.ContainerBytes
import com.yichao.evilgodxu.data.music.playback.container.ContainerOpener
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.Id3v2
import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MpegVersion
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.readBytes
import kotlin.math.roundToLong

/**
 * MPEG 音频容器探测与打开。
 *
 * 跳过 ID3v2 后扫描连续帧头定位流起点，识别首帧的 Xing、Info、VBRI 元数据帧并按
 * 其语义建立定位索引：Xing TOC、Info/裸流恒定码率估算、VBRI 显式位置表。
 */
internal object Mp3Container : ContainerOpener {

    override fun open(source: RandomAccessSource): AudioDemuxer? {
        val id3End = Id3v2.skipTags(source)
        if (source.size - id3End < MIN_FRAME_BYTES) return null
        val scanner = Mp3FrameScanner(source)
        val firstHeader = MpegAudioFrameHeader()
        val searchLimit = minOf(source.size, id3End + MAX_SYNC_SEARCH_BYTES)
        val firstFrameOffset = scanner.findStreamStart(id3End, searchLimit, firstHeader)
        if (firstFrameOffset < 0L) return null
        if (source.size - firstFrameOffset < firstHeader.frameSize) {
            throw DemuxException.MalformedContainer("MP3 首帧不完整")
        }
        val firstFrame = source.readBytes(firstFrameOffset, firstHeader.frameSize)

        val xingTag = seekFrameTag(firstFrame, firstHeader)
        val xingInfo = if (xingTag != null) {
            parseXing(firstFrame, xingOffset(firstHeader) + TAG_BYTES)
        } else {
            null
        }
        val vbriInfo = if (xingTag == null && ContainerBytes.matches(firstFrame, VBRI_TAG_OFFSET, TAG_VBRI)) {
            parseVbri(firstFrame, firstFrameOffset, firstHeader)
        } else {
            null
        }
        val hasSeekFrame = xingTag != null || vbriInfo != null
        val audioStartOffset = if (hasSeekFrame) {
            firstFrameOffset + firstHeader.frameSize
        } else {
            firstFrameOffset
        }
        val audioHeader = MpegAudioFrameHeader()
        if (hasSeekFrame) {
            if (!scanner.readHeaderAt(audioStartOffset, audioHeader) ||
                !MpegAudioHeaders.matchesHeader(audioHeader, firstHeader)
            ) {
                throw DemuxException.MalformedContainer("MP3 元数据帧之后缺少有效音频帧")
            }
        } else {
            audioHeader.copyFrom(firstHeader)
        }
        val encoderDelay = xingInfo?.encoderDelay ?: 0
        val encoderPadding = xingInfo?.encoderPadding ?: 0
        val format = Mp3StreamFormat(
            sampleRate = audioHeader.sampleRate,
            channelCount = audioHeader.channelCount,
            version = audioHeader.version,
            layer = audioHeader.layer,
            samplesPerFrame = audioHeader.samplesPerFrame,
            encoderDelay = encoderDelay,
            encoderPadding = encoderPadding,
        )
        val fallbackCbr = Mp3ConstantBitrateSeekIndex(
            firstFrameOffset = audioStartOffset,
            inputEndOffset = source.size,
            bitrate = audioHeader.bitrate,
            frameSize = audioHeader.frameSize,
        )
        val seekIndex = buildSeekIndex(
            source = source,
            firstFrameOffset = firstFrameOffset,
            firstHeader = firstHeader,
            xingTag = xingTag,
            xingInfo = xingInfo,
            vbriInfo = vbriInfo,
            format = format,
            fallbackCbr = fallbackCbr,
        )
        val dataEnd = (seekIndex.dataEndOffset ?: source.size)
            .coerceIn(audioStartOffset, source.size)
        val info = AudioStreamInfo(
            format = format,
            dataStartOffset = audioStartOffset,
            dataLengthBytes = dataEnd - audioStartOffset,
            durationUs = seekIndex.durationUs,
            encoderDelaySamples = encoderDelay,
            encoderPaddingSamples = encoderPadding,
        )
        return Mp3Demuxer(
            source = source,
            info = info,
            format = format,
            seekIndex = seekIndex,
            scanner = scanner,
            audioStartOffset = audioStartOffset,
            endOffset = dataEnd,
        )
    }

    private fun buildSeekIndex(
        source: RandomAccessSource,
        firstFrameOffset: Long,
        firstHeader: MpegAudioFrameHeader,
        xingTag: String?,
        xingInfo: XingInfo?,
        vbriInfo: VbriInfo?,
        format: Mp3StreamFormat,
        fallbackCbr: Mp3ConstantBitrateSeekIndex,
    ): Mp3SeekIndex {
        if (xingInfo != null) {
            val durationUs = xingDurationUs(xingInfo, format)
            if (xingTag == TAG_XING) {
                if (durationUs != null) {
                    val toc = xingInfo.tableOfContents
                    val declaredDataSize = xingInfo.dataSize
                    if (toc != null && declaredDataSize != null) {
                        val remaining = source.size - firstFrameOffset
                        val dataSize = if (firstFrameOffset + declaredDataSize != source.size) {
                            minOf(declaredDataSize, remaining)
                        } else {
                            declaredDataSize
                        }
                        if (dataSize > firstHeader.frameSize && durationUs > 0L) {
                            return Mp3XingSeekIndex(
                                xingFrameOffset = firstFrameOffset,
                                xingFrameSize = firstHeader.frameSize,
                                dataSize = dataSize,
                                durationUs = durationUs,
                                tableOfContents = toc,
                            )
                        }
                    }
                    return Mp3UnseekableSeekIndex(
                        startOffset = firstFrameOffset + firstHeader.frameSize,
                        durationUs = durationUs,
                    )
                }
                return fallbackCbr
            }
            if (durationUs != null && xingInfo.dataSize != null && xingInfo.frameCount != null &&
                xingInfo.frameCount > 0L
            ) {
                val streamEnd = minOf(firstFrameOffset + xingInfo.dataSize, source.size)
                val audioLength = streamEnd - firstFrameOffset - firstHeader.frameSize
                val averageBitrate = averageBitrate(audioLength, durationUs)
                val averageFrameSize = (audioLength.toDouble() / xingInfo.frameCount).roundToLong()
                if (audioLength > 0L && averageBitrate > 0 && averageFrameSize in 1..Int.MAX_VALUE.toLong()) {
                    return Mp3ConstantBitrateSeekIndex(
                        firstFrameOffset = firstFrameOffset + firstHeader.frameSize,
                        inputEndOffset = streamEnd,
                        bitrate = averageBitrate,
                        frameSize = averageFrameSize.toInt(),
                        explicitDurationUs = durationUs,
                    )
                }
            }
            return fallbackCbr
        }
        if (vbriInfo != null) {
            return Mp3VbriSeekIndex(
                timesUs = vbriInfo.timesUs,
                positions = vbriInfo.positions,
                durationUs = vbriInfo.durationUs,
                dataStartOffset = vbriInfo.dataStartOffset,
                dataEndOffset = minOf(vbriInfo.dataEndOffset, source.size),
            )
        }
        return fallbackCbr
    }

    private fun seekFrameTag(frame: ByteArray, header: MpegAudioFrameHeader): String? {
        val base = xingOffset(header)
        if (frame.size < base + TAG_BYTES) return null
        if (ContainerBytes.matches(frame, base, TAG_XING)) return TAG_XING
        if (ContainerBytes.matches(frame, base, TAG_INFO)) return TAG_INFO
        return null
    }

    private fun xingOffset(header: MpegAudioFrameHeader): Int = when (header.version) {
        MpegVersion.Mpeg1 -> if (header.channelCount == 1) 21 else 36
        else -> if (header.channelCount == 1) 13 else 21
    }

    private fun parseXing(bytes: ByteArray, fieldsStart: Int): XingInfo? {
        if (fieldsStart + 4 > bytes.size) return null
        val flags = readU32be(bytes, fieldsStart)
        var position = fieldsStart + 4
        var frameCount: Long? = null
        if ((flags and FLAG_FRAMES) != 0L) {
            if (position + 4 > bytes.size) return null
            readU32be(bytes, position).takeIf { it > 0L }?.let { frameCount = it }
            position += 4
        }
        var dataSize: Long? = null
        if ((flags and FLAG_BYTES) != 0L) {
            if (position + 4 > bytes.size) return null
            readU32be(bytes, position).takeIf { it > 0L }?.let { dataSize = it }
            position += 4
        }
        var tableOfContents: LongArray? = null
        if ((flags and FLAG_TOC) != 0L) {
            if (position + TOC_BYTES > bytes.size) return null
            tableOfContents = LongArray(TOC_BYTES) { bytes[position + it].toLong() and 0xFF }
            position += TOC_BYTES
        }
        if ((flags and FLAG_QUALITY) != 0L) {
            if (position + 4 > bytes.size) return null
            position += 4
        }
        var encoderDelay: Int? = null
        var encoderPadding: Int? = null
        if (position + LAME_ENCODER_FIELDS_BYTES <= bytes.size) {
            val delayAndPadding = readU24be(bytes, position + LAME_DELAY_OFFSET)
            var delay = (delayAndPadding ushr 12) and 0xFFF
            var padding = delayAndPadding and 0xFFF
            val encoder = String(bytes, position, ENCODER_NAME_BYTES, Charsets.ISO_8859_1)
            if (usesLameGaplessEncoding(encoder)) {
                // Lavf/Lavc 写入的是 LAME 解码延迟之前的原始值，补齐 529 个样本的解码器延迟
                delay += LAME_DECODER_DELAY_SAMPLES
                padding = maxOf(0, padding - LAME_DECODER_DELAY_SAMPLES)
            }
            encoderDelay = delay
            encoderPadding = padding
        }
        return XingInfo(
            frameCount = frameCount,
            dataSize = dataSize,
            tableOfContents = tableOfContents,
            encoderDelay = encoderDelay,
            encoderPadding = encoderPadding,
        )
    }

    private fun parseVbri(
        frame: ByteArray,
        firstFrameOffset: Long,
        header: MpegAudioFrameHeader,
    ): VbriInfo? {
        if (frame.size < VBRI_ENTRIES_OFFSET) return null
        val dataBytes = readU32be(frame, VBRI_BYTES_OFFSET)
        val frameCount = readU32be(frame, VBRI_FRAMES_OFFSET)
        if (frameCount <= 0L) return null
        val entryCount = readU16be(frame, VBRI_ENTRY_COUNT_OFFSET)
        val scale = readU16be(frame, VBRI_SCALE_OFFSET)
        val entrySize = readU16be(frame, VBRI_ENTRY_SIZE_OFFSET)
        if (entryCount == 0 || entrySize !in 1..4) return null
        if (VBRI_ENTRIES_OFFSET + entryCount * entrySize > frame.size) return null
        val sampleCount = frameCount * header.samplesPerFrame
        if (sampleCount <= 1L) return null
        val durationUs = AudioTime.samplesToDurationUs(sampleCount - 1L, header.sampleRate)
        val dataStartOffset = firstFrameOffset + header.frameSize
        val timesUs = LongArray(entryCount)
        val positions = LongArray(entryCount)
        var position = dataStartOffset
        for (index in 0 until entryCount) {
            timesUs[index] = index * durationUs / entryCount
            positions[index] = position
            val entryOffset = VBRI_ENTRIES_OFFSET + index * entrySize
            val segmentSize = when (entrySize) {
                1 -> (frame[entryOffset].toInt() and 0xFF).toLong()
                2 -> readU16be(frame, entryOffset).toLong()
                3 -> readU24be(frame, entryOffset).toLong()
                else -> readU32be(frame, entryOffset)
            }
            position += segmentSize * scale.toLong()
        }
        val declaredEnd = dataStartOffset + dataBytes
        val dataEnd = maxOf(declaredEnd, position)
        return VbriInfo(timesUs, positions, durationUs, dataStartOffset, dataEnd)
    }

    private fun usesLameGaplessEncoding(encoder: String): Boolean =
        encoder.startsWith("LAME") || encoder.startsWith("Lavf") || encoder.startsWith("Lavc")

    private fun xingDurationUs(info: XingInfo, format: Mp3StreamFormat): Long? {
        val frames = info.frameCount ?: return null
        if (frames <= 0L) return null
        var sampleCount = frames * format.samplesPerFrame
        if (info.encoderDelay != null && info.encoderPadding != null) {
            sampleCount -= (info.encoderDelay + info.encoderPadding).toLong()
        }
        if (sampleCount <= 0L) return null
        return AudioTime.samplesToDurationUs(sampleCount - 1L, format.sampleRate)
    }

    private fun averageBitrate(byteLength: Long, durationUs: Long): Int {
        if (byteLength <= 0L || durationUs <= 0L) return 0
        val bitrate = (byteLength.toDouble() * BITS_PER_BYTE * MICROS_PER_SECOND / durationUs).roundToLong()
        return if (bitrate in 1..Int.MAX_VALUE.toLong()) bitrate.toInt() else 0
    }

    private fun readU16be(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun readU24be(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            (bytes[offset + 2].toInt() and 0xFF)

    private fun readU32be(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)

    private class XingInfo(
        val frameCount: Long?,
        val dataSize: Long?,
        val tableOfContents: LongArray?,
        val encoderDelay: Int?,
        val encoderPadding: Int?,
    )

    private class VbriInfo(
        val timesUs: LongArray,
        val positions: LongArray,
        val durationUs: Long,
        val dataStartOffset: Long,
        val dataEndOffset: Long,
    )

    private const val MIN_FRAME_BYTES = 4L
    private const val MAX_SYNC_SEARCH_BYTES = 128L * 1024
    private const val TAG_BYTES = 4
    private const val TAG_XING = "Xing"
    private const val TAG_INFO = "Info"
    private const val TAG_VBRI = "VBRI"
    private const val VBRI_TAG_OFFSET = 36
    private const val VBRI_BYTES_OFFSET = 46
    private const val VBRI_FRAMES_OFFSET = 50
    private const val VBRI_ENTRY_COUNT_OFFSET = 54
    private const val VBRI_SCALE_OFFSET = 56
    private const val VBRI_ENTRY_SIZE_OFFSET = 58
    private const val VBRI_ENTRIES_OFFSET = 62
    private const val FLAG_FRAMES = 0x01L
    private const val FLAG_BYTES = 0x02L
    private const val FLAG_TOC = 0x04L
    private const val FLAG_QUALITY = 0x08L
    private const val TOC_BYTES = 100
    private const val LAME_ENCODER_FIELDS_BYTES = 24
    private const val LAME_DELAY_OFFSET = 21
    private const val ENCODER_NAME_BYTES = 9
    private const val LAME_DECODER_DELAY_SAMPLES = 529
    private const val BITS_PER_BYTE = 8L
    private const val MICROS_PER_SECOND = 1_000_000L
}
