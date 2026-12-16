package com.yichao.evilgodxu.data.music.playback.container

/**
 * 一次定位的结果。
 *
 * [timeUs] 是字节源定位点实际对应的媒体时间，[byteOffset] 是源内绝对偏移；
 * 压缩格式可能落在目标之前的关键帧上，由解码管线向后丢弃到请求时间。
 * [exact] 表示落点是否与请求时间（钳制后）完全一致。
 */
internal data class SeekTarget(
    val timeUs: Long,
    val byteOffset: Long,
    val exact: Boolean,
)

/**
 * 容器定位索引：把媒体时间映射到源内合法字节偏移。
 *
 * 不同容器以不同形态提供索引，调用侧只依赖本接口；无索引流返回唯一起点。
 */
internal interface SeekIndex {
    val isSeekable: Boolean

    /** 索引来自码率/长度等估算时为 true，与容器显式样本表区分 */
    val isEstimated: Boolean get() = false

    fun resolve(timeUs: Long): SeekTarget
}

/**
 * 定长帧线性索引：PCM、AMR、ADTS 等按固定帧长推进的流，
 * 偏移由「帧序号 × 帧长」直接算出，不需要索引表。
 */
internal class FrameLinearSeekIndex(
    private val dataStartOffset: Long,
    private val frameSize: Int,
    private val sampleRate: Int,
    private val frameCount: Long,
    override val isEstimated: Boolean = false,
) : SeekIndex {
    private val durationUs: Long = AudioTime.samplesToDurationUs(frameCount, sampleRate)

    override val isSeekable: Boolean = frameCount > 0L

    override fun resolve(timeUs: Long): SeekTarget {
        val clampedUs = timeUs.coerceIn(0L, durationUs)
        val frame = AudioTime.firstFrameAtOrAfter(clampedUs, sampleRate).coerceIn(0L, frameCount)
        val landedUs = AudioTime.samplesToDurationUs(frame, sampleRate)
        return SeekTarget(
            timeUs = landedUs,
            byteOffset = dataStartOffset + frame * frameSize.toLong(),
            exact = landedUs == clampedUs,
        )
    }
}

/** 无索引且总样本未知的流：唯一合法落点是数据起点 */
internal class UnseekableIndex(
    private val dataStartOffset: Long,
) : SeekIndex {
    override val isSeekable: Boolean = false

    override fun resolve(timeUs: Long): SeekTarget = SeekTarget(
        timeUs = 0L,
        byteOffset = dataStartOffset,
        exact = timeUs == 0L,
    )
}
