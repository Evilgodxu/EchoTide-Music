package com.yichao.evilgodxu.data.music.playback.pipeline

import android.media.AudioFormat
import com.yichao.evilgodxu.data.music.playback.PcmConversion
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.packIntPcm
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 写出端前的整块整形：按线性增益缩放并保持目标编码，经复用直接缓冲交给设备。
 *
 * 增益在写出端按块施加，而不是像旧路径那样读一份随时会变的主线程系数；
 * 系数由核心门控随已提交参数传入，同一块内恒定。
 */
internal class PcmGainPacker {

    private var scratch: ByteBuffer = EMPTY

    /**
     * 把 [source] 的整帧打包进复用缓冲并返回（position=0，limit=包长）。
     * 末尾不足一帧的零头丢弃；[source] 整体被消费，便于调用方按已接受字节记账。
     * 无可用整帧时返回空缓冲。
     */
    fun pack(
        source: ByteBuffer,
        encoding: PcmEncoding,
        channelCount: Int,
        gain: Float,
    ): ByteBuffer = pack(source, encoding, encoding, channelCount, gain)

    /**
     * 把 [source] 从 [sourceEncoding] 转成 [targetEncoding] 并按增益缩放，经复用缓冲返回。
     * 末尾不足一帧的零头丢弃；[source] 整体被消费，便于调用方按已接受字节记账。
     * 无可用整帧时返回空缓冲。
     */
    fun pack(
        source: ByteBuffer,
        sourceEncoding: PcmEncoding,
        targetEncoding: PcmEncoding,
        channelCount: Int,
        gain: Float,
    ): ByteBuffer {
        val frameSize = sourceEncoding.bytesPerSample * channelCount
        val usable = if (frameSize > 0) source.remaining() / frameSize * frameSize else 0
        if (usable <= 0) {
            source.position(source.limit())
            return EMPTY
        }
        val frameCount = usable / frameSize
        val targetBytes = frameCount * channelCount * targetEncoding.bytesPerSample
        val target = scratchFor(targetBytes)
        val sourceLimit = source.limit()
        source.limit(source.position() + usable)
        packIntPcm(
            source,
            target,
            audioFormatEncoding(sourceEncoding),
            audioFormatEncoding(targetEncoding),
            gain,
        )
        source.limit(sourceLimit)
        // 零头不再参与本次或下次打包
        source.position(sourceLimit)
        target.flip()
        return target
    }

    private fun scratchFor(size: Int): ByteBuffer {
        val current = scratch
        if (current.capacity() >= size) {
            current.clear()
            return current
        }
        return ByteBuffer.allocateDirect(size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .also { scratch = it }
    }

    private companion object {
        val EMPTY: ByteBuffer = ByteBuffer.allocateDirect(0)
    }
}

/**
 * 解码核编码到平台音频编码的映射，取值与 AudioFormat 的 ENCODING_PCM_* 一致。
 * 写出端不依赖 Media3，故不经其 C 常量转手。
 */
internal fun audioFormatEncoding(encoding: PcmEncoding): Int = when (encoding) {
    PcmEncoding.FLOAT -> AudioFormat.ENCODING_PCM_FLOAT
    PcmEncoding.INT16 -> AudioFormat.ENCODING_PCM_16BIT
    PcmEncoding.INT24 -> AudioFormat.ENCODING_PCM_24BIT_PACKED
    PcmEncoding.INT32 -> AudioFormat.ENCODING_PCM_32BIT
}