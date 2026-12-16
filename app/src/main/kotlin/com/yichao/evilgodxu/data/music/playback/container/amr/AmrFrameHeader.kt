package com.yichao.evilgodxu.data.music.playback.container.amr

import com.yichao.evilgodxu.data.music.playback.container.DemuxException

/** AMR 流变体：窄带与宽带各自的签名、采样率与每帧样本数 */
internal enum class AmrBand(
    val label: String,
    val signature: String,
    val sampleRate: Int,
    val samplesPerFrame: Int,
) {
    NarrowBand(
        label = "NB",
        signature = "#!AMR\n",
        sampleRate = 8_000,
        samplesPerFrame = 160,
    ),
    WideBand(
        label = "WB",
        signature = "#!AMR-WB\n",
        sampleRate = 16_000,
        samplesPerFrame = 320,
    ),
}

/**
 * AMR 帧头（1 字节 TOC）与模式表。
 *
 * 帧长表按 RFC 4867 的存储格式给出，包含 TOC 头字节本身；
 * 帧类型是否合法与流是窄带还是宽带有关，保留类型视为畸形帧头。
 */
internal object AmrHeaders {

    /** 每帧固定 20 ms：窄带 160 样本、宽带 320 样本 */
    const val FRAME_DURATION_US = 20_000L

    /** bit7 的 P 位与末尾两个 R 填充位都必须为 0 */
    private const val RESERVED_MASK = 0x83
    private const val FRAME_TYPE_SHIFT = 3
    private const val FRAME_TYPE_MASK = 0x0F

    /** 窄带：0..11 为语音与各类 SID/静默模式，12..14 保留，15 为无数据 */
    private val NB_FRAME_BYTES = intArrayOf(
        13, 14, 16, 18, 20, 21, 27, 32,
        6, 7, 6, 6,
        1, 1, 1, 1,
    )

    /** 宽带：0..9 为语音与静默模式，10..13 保留，14 为丢帧，15 为无数据 */
    private val WB_FRAME_BYTES = intArrayOf(
        18, 24, 33, 37, 41, 47, 51, 59, 61, 6,
        1, 1, 1, 1, 1, 1,
    )

    /**
     * 解析 TOC 字节得到整帧字节数（含 TOC 头）。
     * 填充位非 0 或帧类型为保留模式时抛 [DemuxException.MalformedContainer]。
     */
    fun frameSize(band: AmrBand, tocByte: Int): Int {
        val header = tocByte and 0xFF
        if (header and RESERVED_MASK != 0) {
            throw DemuxException.MalformedContainer(
                "AMR-${band.label} 帧头填充位非法：0x${header.toString(16)}",
            )
        }
        val frameType = (header ushr FRAME_TYPE_SHIFT) and FRAME_TYPE_MASK
        if (!isValidFrameType(band, frameType)) {
            throw DemuxException.MalformedContainer(
                "非法 AMR-${band.label} 帧类型 $frameType",
            )
        }
        return frameBytes(band)[frameType]
    }

    private fun isValidFrameType(band: AmrBand, frameType: Int): Boolean = when (band) {
        AmrBand.NarrowBand -> frameType <= 11 || frameType == 15
        AmrBand.WideBand -> frameType <= 9 || frameType >= 14
    }

    private fun frameBytes(band: AmrBand): IntArray = when (band) {
        AmrBand.NarrowBand -> NB_FRAME_BYTES
        AmrBand.WideBand -> WB_FRAME_BYTES
    }
}