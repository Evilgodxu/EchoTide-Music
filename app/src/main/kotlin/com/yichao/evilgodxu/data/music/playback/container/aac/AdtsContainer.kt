package com.yichao.evilgodxu.data.music.playback.container.aac

import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.ContainerOpener
import com.yichao.evilgodxu.data.music.playback.container.Id3v2
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource

/**
 * 裸 ADTS AAC 容器探测与打开。
 *
 * 跳过前置 ID3v2 后按连续多帧确认流起点，帧按固定头字段解析并交付去头后的访问单元；
 * 时长与定位来自起始连续帧的平均帧长估算，定位落点由解复用器向后重同步到真实帧头。
 */
internal object AdtsContainer : ContainerOpener {

    override fun open(source: RandomAccessSource): AudioDemuxer? {
        val tagEnd = Id3v2.skipTags(source)
        if (source.size - tagEnd < AdtsHeaders.MIN_HEADER_BYTES) return null
        val scanner = AdtsFrameScanner(source)
        val firstHeader = AdtsFrameHeader()
        val searchLimit = minOf(source.size, tagEnd + MAX_SYNC_SEARCH_BYTES)
        val firstFrameOffset = scanner.findStreamStart(tagEnd, searchLimit, firstHeader)
        if (firstFrameOffset < 0L) return null

        val format = AacStreamFormat(
            sampleRate = firstHeader.sampleRate,
            channelCount = firstHeader.channelCount,
            audioObjectType = AUDIO_OBJECT_TYPE_AAC_LC,
            samplingFrequencyIndex = firstHeader.samplingFrequencyIndex,
            channelConfiguration = firstHeader.channelConfiguration,
        )
        val averageFrameSize = scanner.averageFrameSize(firstFrameOffset, firstHeader, MAX_AVERAGE_FRAMES)
        val samplesPerFrame = AAC_FRAME_SAMPLES * (firstHeader.rawDataBlocks + 1)
        val frameDurationUs = AudioTime.samplesToDurationUs(samplesPerFrame, format.sampleRate)
        val bitrate = (averageFrameSize.toLong() * BITS_PER_BYTE * MICROS_PER_SECOND / frameDurationUs).toInt()
        val seekIndex = AdtsSeekIndex(
            firstFrameOffset = firstFrameOffset,
            inputEndOffset = source.size,
            bitrate = bitrate,
            frameSize = averageFrameSize,
        )
        val info = AudioStreamInfo(
            format = format,
            dataStartOffset = firstFrameOffset,
            dataLengthBytes = source.size - firstFrameOffset,
            durationUs = seekIndex.durationUs,
        )
        return AdtsDemuxer(
            source = source,
            info = info,
            format = format,
            seekIndex = seekIndex,
            scanner = scanner,
            signature = AdtsHeaders.signatureOf(firstHeader),
            firstFrameOffset = firstFrameOffset,
            endOffset = source.size,
        )
    }

    private const val MAX_SYNC_SEARCH_BYTES = 128L * 1024
    private const val MAX_AVERAGE_FRAMES = 1_000
    private const val AAC_FRAME_SAMPLES = 1_024L
    private const val AUDIO_OBJECT_TYPE_AAC_LC = 2
    private const val BITS_PER_BYTE = 8L
    private const val MICROS_PER_SECOND = 1_000_000L
}
