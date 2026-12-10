package com.yichao.evilgodxu.data.music.analysis

import com.yichao.evilgodxu.data.music.playback.alac.AlacNativeDecoder
import com.yichao.evilgodxu.data.music.playback.alac.AlacSpecificConfig
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.nio.ByteBuffer

/**
 * 把 ALAC 帧写成交错浮点 PCM。
 * 直接缓冲交给 native 原地写，不经 Kotlin 侧中转。
 */
internal class AlacFramePcm(private val config: AlacSpecificConfig) {

    // 按整帧预置容量，逐帧复用同一块
    private val buffer: ByteBuffer =
        ByteBuffer.allocateDirect(config.frameLength * config.channelCount * Float.SIZE_BYTES)

    /**
     * 写入当前帧，返回本帧视图。
     * 缓冲逐帧复用，下次 encode 前有效。
     */
    fun encode(decoder: AlacNativeDecoder): ByteBuffer {
        val byteCount = decoder.writePcm(buffer, PcmEncoding.FLOAT)
        buffer.position(0)
        buffer.limit(byteCount)
        return buffer
    }
}
