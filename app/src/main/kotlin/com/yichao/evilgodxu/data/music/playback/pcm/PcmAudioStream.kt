package com.yichao.evilgodxu.data.music.playback.pcm

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import com.yichao.evilgodxu.data.music.playback.PcmConversion

/**
 * 线性 PCM 载荷的输出与跳转。
 *
 * 字节序与位深已由容器层换算成 media3 的 PCM 编码，这里只负责切块、打时间戳与按时间换算字节偏移，
 * 不读样本。定长帧的容器可以按「帧数 × 帧长」直接定位，跳转不需要索引表。
 */
@OptIn(UnstableApi::class)
internal class PcmAudioStream(
    output: ExtractorOutput,
    format: Format,
    private val sampleRate: Int,
    private val frameSize: Int,
    private val dataStartPosition: Long,
    private val dataSizeBytes: Long,
) {

    private val seekMap = PcmSeekMap()

    private val trackOutput: TrackOutput = output.track(0, C.TRACK_TYPE_AUDIO)

    /** 已交付字节数，决定下一块的时间戳 */
    private var deliveredBytes = 0L

    /** 待生效的跳转目标，负数表示没有 */
    private var pendingSeekBytes = -1L

    init {
        output.seekMap(seekMap)
        trackOutput.format(format)
        trackOutput.durationUs(seekMap.getDurationUs())
        // 只有一条轨道，声明完即可进入准备态
        output.endTracks()
    }

    /** 记录跳转目标，下一次读取时落到新位置 */
    fun seek(timeUs: Long) {
        pendingSeekBytes = bytesOfTime(timeUs)
    }

    fun read(input: ExtractorInput, positionHolder: PositionHolder): Int {
        val seekBytes = pendingSeekBytes
        if (seekBytes >= 0) {
            pendingSeekBytes = -1
            deliveredBytes = seekBytes
            positionHolder.position = dataStartPosition + seekBytes
            return Extractor.RESULT_SEEK
        }
        val remaining = dataSizeBytes - deliveredBytes
        // 末尾不足一帧的字节不是完整样本，丢弃
        if (remaining < frameSize) return Extractor.RESULT_END_OF_INPUT
        val chunkBytes = (minOf(remaining, MAX_SAMPLE_BYTES.toLong()) / frameSize * frameSize).toInt()
        // 一次 read 可能只拿到半块：短读若直接当样本交出去，样本边界就落在帧中间，
        // 之后输出端再也凑不出完整帧，只能一直等那几字节。凑满整块或到输入末尾为止
        var appended = 0
        while (appended < chunkBytes) {
            val read = trackOutput.sampleData(input, chunkBytes - appended, true)
            if (read <= 0) break
            appended += read
        }
        // 输入提前结束仍可能停在半帧上，尾部零头不进样本队列
        val aligned = appended / frameSize * frameSize
        if (aligned <= 0) return Extractor.RESULT_END_OF_INPUT
        val timeUs = PcmConversion.sampleCountToDurationUs(deliveredBytes / frameSize, sampleRate)
        trackOutput.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, aligned, 0, null)
        deliveredBytes += aligned
        return Extractor.RESULT_CONTINUE
    }

    /** 时间换算到载荷内字节偏移，按帧向下取整 */
    private fun bytesOfTime(timeUs: Long): Long {
        val clamped = timeUs.coerceIn(0, seekMap.getDurationUs())
        val frames = PcmConversion.durationUsToSampleCount(clamped, sampleRate)
        return (frames * frameSize).coerceIn(0, dataSizeBytes)
    }

    private inner class PcmSeekMap : SeekMap {

        private val durationUs = PcmConversion.sampleCountToDurationUs(
            dataSizeBytes / frameSize,
            sampleRate,
        )

        override fun isSeekable(): Boolean = true

        override fun getDurationUs(): Long = durationUs

        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            val bytes = bytesOfTime(timeUs)
            val seekTimeUs = PcmConversion.sampleCountToDurationUs(bytes / frameSize, sampleRate)
            return SeekMap.SeekPoints(SeekPoint(seekTimeUs, dataStartPosition + bytes))
        }
    }

    private companion object {
        /** 单次交给样本队列的字节数，够大才不至于每帧一次回调 */
        const val MAX_SAMPLE_BYTES = 64 * 1024
    }
}
