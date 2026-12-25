package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.pcm.PcmConversion
import com.yichao.evilgodxu.data.music.playback.pcm.PcmSampleEncoding
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.pcm.packIntPcm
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
        rampFrames: Int = 0,
    ): ByteBuffer {
        val targetGain = gain.coerceIn(0f, 4f)
        val frameSize = sourceEncoding.bytesPerSample * channelCount
        val usable = if (frameSize > 0) source.remaining() / frameSize * frameSize else 0
        if (usable <= 0) {
            source.position(source.limit())
            return EMPTY
        }
        val end = source.position() + usable
        val limit = source.limit()
        val frameCount = usable / frameSize
        val targetBytes = frameCount * channelCount * targetEncoding.bytesPerSample
        val target = scratchFor(targetBytes)
        val start = source.position()
        source.limit(end)
        if (rampFrames <= 0 && sourceEncoding == targetEncoding && targetGain == 1f) {
            // 统一增益且编码相同不代表可以交出源缓冲：写出端要保留未接纳的余量，
            // 源缓冲仍须整块消费。只省掉逐样本缩放与往返，结果仍写入自有复用缓冲。
            target.put(source)
            source.limit(limit)
            source.position(limit)
            target.flip()
            return target
        }
        target.order(ByteOrder.nativeOrder())
        val ramp = rampFrames.coerceIn(0, frameCount)
        if (ramp > 0) {
            val rampBytes = ramp * frameSize
            source.limit(start + rampBytes)
            for (frame in 0 until ramp) {
                val rampGain = targetGain * frame / ramp
                packIntPcm(source.duplicate().apply { limit(position() + frameSize) }, target, audioFormatEncoding(sourceEncoding), audioFormatEncoding(targetEncoding), rampGain)
                source.position(source.position() + frameSize)
            }
            source.limit(end)
        }
        packIntPcm(source, target, audioFormatEncoding(sourceEncoding), audioFormatEncoding(targetEncoding), targetGain)
        // 零头不再参与本次或下次打包
        source.limit(limit)
        source.position(limit)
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
 * 直接用本项目的数值，避免纯 Kotlin 单测里的平台桩把编码都读成 0。
 */
internal fun audioFormatEncoding(encoding: PcmEncoding): Int = when (encoding) {
    PcmEncoding.FLOAT -> PcmSampleEncoding.PCM_FLOAT
    PcmEncoding.INT16 -> PcmSampleEncoding.PCM_16BIT
    PcmEncoding.INT24 -> PcmSampleEncoding.PCM_24BIT
    PcmEncoding.INT32 -> PcmSampleEncoding.PCM_32BIT
}
