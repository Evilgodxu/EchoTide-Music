package com.yichao.evilgodxu.data.music.playback.container.amr

import com.yichao.evilgodxu.data.music.playback.container.AmrStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.ContainerBytes
import com.yichao.evilgodxu.data.music.playback.container.ContainerOpener
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.UnseekableIndex
import com.yichao.evilgodxu.data.music.playback.container.readBytes

/**
 * AMR-NB / AMR-WB 裸流探测与打开（RFC 4867 存储格式）。
 *
 * 文件头 `#!AMR\n` / `#!AMR-WB\n` 之后是连续的 TOC 帧，每帧固定 20 ms、帧长随模式变化。
 * 起始至多 20 帧尺寸一致时按恒定码率估算时长与定位；尺寸不一致则回退不可定位，
 * 与 Media3 `AmrExtractor` 启用恒定码率定位时的判定一致。
 */
internal object AmrContainer : ContainerOpener {

    override fun open(source: RandomAccessSource): AudioDemuxer? {
        val band = detectBand(source) ?: return null
        val dataStart = signatureLength(band).toLong()
        val format = AmrStreamFormat(
            sampleRate = band.sampleRate,
            channelCount = CHANNELS,
            wideBand = band == AmrBand.WideBand,
        )
        if (dataStart >= source.size) {
            return AmrDemuxer(
                source = source,
                info = AudioStreamInfo(
                    format = format,
                    dataStartOffset = dataStart,
                    dataLengthBytes = 0L,
                    durationUs = null,
                ),
                format = format,
                band = band,
                seekIndex = UnseekableIndex(dataStart),
                firstFrameOffset = dataStart,
                endOffset = dataStart,
            )
        }
        val firstFrameSize = AmrHeaders.frameSize(band, readTocByte(source, dataStart))
        val uniformSize = probeUniformFrames(source, band, dataStart, firstFrameSize)
        val seekIndex: SeekIndex
        val durationUs: Long?
        if (uniformSize) {
            val bitrate = (
                firstFrameSize.toLong() * BITS_PER_BYTE * MICROS_PER_SECOND /
                    AmrHeaders.FRAME_DURATION_US
                ).toInt()
            val constantBitrateIndex = AmrSeekIndex(
                firstFrameOffset = dataStart,
                inputEndOffset = source.size,
                bitrate = bitrate,
                frameSize = firstFrameSize,
            )
            seekIndex = constantBitrateIndex
            durationUs = constantBitrateIndex.durationUs
        } else {
            seekIndex = UnseekableIndex(dataStart)
            durationUs = null
        }
        val info = AudioStreamInfo(
            format = format,
            dataStartOffset = dataStart,
            dataLengthBytes = source.size - dataStart,
            durationUs = durationUs,
        )
        return AmrDemuxer(
            source = source,
            info = info,
            format = format,
            band = band,
            seekIndex = seekIndex,
            firstFrameOffset = dataStart,
            endOffset = source.size,
        )
    }

    private fun detectBand(source: RandomAccessSource): AmrBand? {
        if (source.size < signatureLength(AmrBand.NarrowBand)) return null
        val probeLength = minOf(source.size, signatureLength(AmrBand.WideBand).toLong()).toInt()
        val head = source.readBytes(0, probeLength)
        if (head.size >= signatureLength(AmrBand.NarrowBand) &&
            ContainerBytes.matches(head, 0, AmrBand.NarrowBand.signature)
        ) {
            return AmrBand.NarrowBand
        }
        if (head.size >= signatureLength(AmrBand.WideBand) &&
            ContainerBytes.matches(head, 0, AmrBand.WideBand.signature)
        ) {
            return AmrBand.WideBand
        }
        return null
    }

    /**
     * 检查首个 TOC 之后至多 19 帧是否与首帧同长。
     * 后续帧头损坏留给顺序读取报畸形，不在此提前失败，以免丢掉已可播放的前缀。
     */
    private fun probeUniformFrames(
        source: RandomAccessSource,
        band: AmrBand,
        dataStart: Long,
        firstFrameSize: Int,
    ): Boolean {
        var offset = dataStart + firstFrameSize
        var sameSizeCount = 1
        while (sameSizeCount < SAME_SIZE_THRESHOLD && offset < source.size) {
            val frameSize = try {
                AmrHeaders.frameSize(band, readTocByte(source, offset))
            } catch (_: DemuxException.MalformedContainer) {
                return false
            }
            if (frameSize != firstFrameSize) return false
            sameSizeCount++
            offset += frameSize
        }
        return true
    }

    private fun signatureLength(band: AmrBand): Int = band.signature.length

    private fun readTocByte(source: RandomAccessSource, offset: Long): Int =
        source.readBytes(offset, 1)[0].toInt() and 0xFF

    /** 与 Media3 一致：起始 20 个同尺寸帧即可判定为恒定码率 */
    private const val SAME_SIZE_THRESHOLD = 20
    private const val CHANNELS = 1
    private const val BITS_PER_BYTE = 8L
    private const val MICROS_PER_SECOND = 1_000_000L
}