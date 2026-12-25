package com.yichao.evilgodxu.data.music.playback.pcm
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * 按编码器延迟与填充裁剪首尾样本，字节口径为输入帧。
 *
 * 延迟的样本不属于媒体时间，直接丢弃；填充要等到曲末才知道是不是真填充，
 * 故滞留规定字节，曲末整块丢弃，跳转后整块放出。
 * 两个接收器的输入格式相同，裁剪在转码之前完成，逻辑只此一份。
 */
internal class PcmTrimmer(
    private val frameSize: Int,
    encoderDelay: Int,
    encoderPadding: Int,
) {

    /** 还需丢弃的起裁字节 */
    private var skipBytes: Int = encoderDelay.coerceAtLeast(0) * frameSize

    /** 尾裁滞留区容量，0 表示无尾裁 */
    private val holdBytes: Int = encoderPadding.coerceAtLeast(0) * frameSize

    private var held: ByteArray = if (holdBytes > 0) ByteArray(holdBytes) else EMPTY_BYTES

    private var heldSize = 0

    /** 尾裁是否成立，跳转后作废 */
    private var armed = true

    private var assembly: ByteBuffer? = null

    /** 两端都不裁时不做任何搬运：独占链路的整型零拷贝直送得以保留 */
    private val active: Boolean = skipBytes > 0 || holdBytes > 0

    /**
     * 裁剪一块输入，返回本次可以交出的字节。
     * 返回缓冲可能是入参本身，也可能是内部复用缓冲，调用方须当次用尽。
     */
    fun trim(source: ByteBuffer): ByteBuffer {
        if (!active) return source
        if (skipBytes > 0) {
            val skip = min(source.remaining(), skipBytes)
            source.position(source.position() + skip)
            skipBytes -= skip
            if (skipBytes > 0) return EMPTY
        }
        if (holdBytes == 0) return source

        val remaining = source.remaining()
        // 可写字节数＝滞留区腾出的量
        val releaseBytes = heldSize + remaining - holdBytes
        val fromHeld = releaseBytes.coerceIn(0, heldSize)
        val fromSource = (releaseBytes - fromHeld).coerceIn(0, remaining)
        val assembledBytes = fromHeld + fromSource
        val assembled = if (assembledBytes > 0) {
            val target = assemblyBuffer(assembledBytes)
            target.put(held, 0, fromHeld)
            if (fromSource > 0) {
                val chunk = source.duplicate()
                chunk.limit(source.position() + fromSource)
                target.put(chunk)
                source.position(source.position() + fromSource)
            }
            target.flip()
            target
        } else {
            EMPTY
        }
        // 左移滞留区，再接本次输入的剩余
        val kept = heldSize - fromHeld
        if (kept > 0) System.arraycopy(held, fromHeld, held, 0, kept)
        heldSize = kept
        val tail = source.remaining()
        if (tail > 0) {
            source.get(held, heldSize, tail)
            heldSize += tail
        }
        return assembled
    }

    /**
     * 曲末交出滞留区：未跳转过则整块即填充，丢弃；跳转过则末段不是文件尾，照常播出。
     * 返回 null 表示没有要补的字节。
     */
    fun onEndOfStream(): ByteBuffer? {
        if (armed) {
            heldSize = 0
            return null
        }
        return releaseHeld()
    }

    /** 冲刷：丢弃滞留并作废尾裁 */
    fun flush() {
        heldSize = 0
        armed = false
    }

    private fun releaseHeld(): ByteBuffer? {
        val size = heldSize
        if (size <= 0) return null
        val target = assemblyBuffer(size)
        target.put(held, 0, size)
        target.flip()
        heldSize = 0
        return target
    }

    private fun assemblyBuffer(size: Int): ByteBuffer {
        val current = assembly
        if (current != null && current.capacity() >= size) {
            current.clear()
            return current
        }
        return ByteBuffer.allocateDirect(size)
            .order(ByteOrder.nativeOrder())
            .also { assembly = it }
    }

    private companion object {
        val EMPTY: ByteBuffer = ByteBuffer.allocateDirect(0)
        val EMPTY_BYTES = ByteArray(0)
    }
}
