package com.yichao.evilgodxu.data.music.analysis

import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 把一帧样本写成交错浮点 PCM。
 * 直接缓冲交给 native 原地写，不经 Kotlin 侧中转；各格式的解码器共用这一块。
 * 缓冲按实际帧长扩容后复用，长帧与短帧混排也不浪费。
 */
internal class FramePcm {

    private var buffer: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)

    /**
     * 写入当前帧，返回本帧视图。
     * 缓冲逐帧复用，下次 encode 前有效。
     */
    fun encode(decoder: InProcessDecoder): ByteBuffer {
        val byteCount = decoder.frameByteCount(PcmEncoding.FLOAT)
        if (buffer.capacity() < byteCount) {
            // native 按本机小端写出，视图保持小端才能按原值读回
            buffer = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.LITTLE_ENDIAN)
        }
        val written = decoder.writePcm(buffer, PcmEncoding.FLOAT)
        buffer.position(0)
        buffer.limit(written)
        return buffer
    }
}
