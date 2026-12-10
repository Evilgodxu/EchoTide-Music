package com.yichao.evilgodxu.data.music.playback.codec

import java.nio.ByteBuffer

/**
 * 进程内解码库的唯一入口。
 *
 * 平台在 Android 14–16 上不提供 ALAC 等格式的进程内解码器，本库自建解码核补上；
 * 各格式共用一个 so 与一份状态码表，新增格式只加一对建/解/写入口。
 * 句柄由调用方持有，销毁之后不得再使用。
 */
internal object NativeCodec {

    init {
        System.loadLibrary("echotide_codec")
    }

    /** 建 ALAC 解码核；返回句柄 */
    external fun createAlac(
        frameLength: Int,
        bitDepth: Int,
        pb: Int,
        mb: Int,
        kb: Int,
        channelCount: Int,
    ): Long

    /** 解一帧；返回本帧样本数，为负即失败码 */
    external fun decodeAlac(handle: Long, data: ByteArray, length: Int): Int

    /**
     * 把刚解出的那一帧写成交错 PCM，直接写进 out（须为直接缓冲）。
     * 返回写入字节数；为负即失败码。
     */
    external fun writePcmAlac(handle: Long, out: ByteBuffer, encoding: Int): Int

    external fun destroyAlac(handle: Long)

    /** 建 FLAC 解码核；返回句柄 */
    external fun createFlac(
        sampleRate: Int,
        channelCount: Int,
        bitsPerSample: Int,
        maxBlockSize: Int,
    ): Long

    /** 解一帧；返回本帧每声道样本数，为负即失败码 */
    external fun decodeFlac(handle: Long, data: ByteArray, offset: Int, length: Int): Int

    /**
     * 容错解一帧：坏帧先跳到下一个帧头再解，找不到可解帧返回负值。
     * [offset]、[length] 是 data 里的窗口。
     */
    external fun decodeFlacResynced(handle: Long, data: ByteArray, offset: Int, length: Int): Int

    /** 上一次 decodeFlacResynced 为对齐帧头跳过的字节数 */
    external fun flacSkippedBytes(handle: Long): Int

    /** 用上一帧块长把样本清零作等长静音；块长未知返回负值 */
    external fun flacPrepareSilence(handle: Long): Int

    /** 上一次 decodeFlac 消耗的字节数 */
    external fun flacConsumedBytes(handle: Long): Int

    /** 把刚解出的那一帧写成 PCM，直接写进 out（须为直接缓冲）；返回写入字节数 */
    external fun writePcmFlac(handle: Long, out: ByteBuffer, encoding: Int): Int

    external fun destroyFlac(handle: Long)

    external fun createAac(sampleRate: Int, channelCount: Int): Long

    external fun decodeAac(handle: Long, data: ByteArray, offset: Int, length: Int): Int

    external fun writePcmAac(handle: Long, out: ByteBuffer, encoding: Int): Int

    external fun destroyAac(handle: Long)

    /** 建 MP3 解码核；返回句柄 */
    external fun createMp3(sampleRate: Int, channelCount: Int): Long

    /** 从 data 的 offset 起解一帧；返回本帧每声道样本数，为负即失败码 */
    external fun decodeMp3(handle: Long, data: ByteArray, offset: Int, length: Int): Int

    /** 上一次 decodeMp3 消耗的字节数（含帧头与填充位） */
    external fun mp3ConsumedBytes(handle: Long): Int

    /** 把刚解出的那一帧写成 PCM，直接写进 out（须为直接缓冲）；返回写入字节数 */
    external fun writePcmMp3(handle: Long, out: ByteBuffer, encoding: Int): Int

    external fun destroyMp3(handle: Long)

    /** 建 Opus 解码核；csd 为 OpusHead，返回句柄，0 表示头部不受支持 */
    external fun createOpus(csd: ByteArray, fallbackChannels: Int): Long

    /** 解一个 Opus 包；返回本包每声道样本数，为负即失败码 */
    external fun decodeOpus(handle: Long, data: ByteArray, offset: Int, length: Int): Int

    /** 丢包隐藏：按 frameSamples 外推补齐，返回交出的每声道样本数 */
    external fun concealOpus(handle: Long, frameSamples: Int): Int

    /** 把刚解出的那一包写成 PCM，直接写进 out（须为直接缓冲） */
    external fun writePcmOpus(handle: Long, out: ByteBuffer, encoding: Int): Int

    external fun destroyOpus(handle: Long)

    /** 负返回码的说明，与 native 侧 Status 一一对应 */
    fun describe(status: Int): String = when (status) {
        STATUS_EMPTY_FRAME -> "空样本"
        STATUS_STREAM_TRUNCATED -> "位流在解出预期内容之前结束"
        STATUS_UNSUPPORTED_ELEMENT -> "不支持的语法元素"
        STATUS_HEADER_OUT_OF_RANGE -> "帧头字段越界"
        STATUS_OUTPUT_TOO_SMALL -> "输出缓冲不足以容纳本帧"
        STATUS_STATE_MISMATCH -> "解码器状态与流不匹配"
        STATUS_INVALID_HANDLE -> "解码器句柄无效"
        STATUS_FRAME_SYNC_LOST -> "区间内找不到可解的帧"
        else -> "解码失败（$status）"
    }

    private const val STATUS_EMPTY_FRAME = -1
    private const val STATUS_STREAM_TRUNCATED = -2
    private const val STATUS_UNSUPPORTED_ELEMENT = -3
    private const val STATUS_HEADER_OUT_OF_RANGE = -4
    private const val STATUS_OUTPUT_TOO_SMALL = -5
    private const val STATUS_STATE_MISMATCH = -6
    private const val STATUS_INVALID_HANDLE = -7
    private const val STATUS_FRAME_SYNC_LOST = -8
}

/** 与 native 侧 PcmEncoding 的序数一一对应 */
internal enum class PcmEncoding(
    val bytesPerSample: Int,
) {
    FLOAT(4),
    INT16(2),
    INT24(3),
    INT32(4),
}
