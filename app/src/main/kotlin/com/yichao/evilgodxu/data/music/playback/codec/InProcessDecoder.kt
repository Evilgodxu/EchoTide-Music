package com.yichao.evilgodxu.data.music.playback.codec

import java.io.Closeable
import java.nio.ByteBuffer

/**
 * 进程内解码器的统一形状。
 * 播放与分析两路按此取 PCM，具体格式（ALAC/FLAC/…）由构造处决定，调用侧不问来源。
 */
internal interface InProcessDecoder : Closeable {

    /** 解码器展示名，供音频信息面板标注现役解码路径 */
    val decoderName: String get() = this::class.simpleName ?: "Decoder"

    val channelCount: Int

    val sampleRate: Int

    /**
     * 实际输出的采样率。多数核与构造时一致；AAC 的 SBR 生效后会翻倍，
     * 首帧之前还报不出来，此时仍回落到 [sampleRate]。
     */
    val outputSampleRate: Int get() = sampleRate

    /** 本次解出的每声道样本数 */
    val sampleCount: Int

    /** 解一帧；length 为本帧字节数，失败抛 [IllegalArgumentException] */
    fun decode(data: ByteArray, length: Int)

    /**
     * 解一帧，损坏帧由实现自行处置（跳过、补静音等），仍解不出才抛。
     * 默认不提供容错，与 [decode] 相同。
     */
    fun decodeSkippingCorrupt(data: ByteArray, length: Int) = decode(data, length)

    /** 一帧写成 [encoding] 后的字节数 */
    fun frameByteCount(encoding: PcmEncoding): Int

    /** 把刚解出的这一帧写成 PCM；out 须为直接缓冲，返回写入字节数 */
    fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int

    override fun close() = Unit
}
