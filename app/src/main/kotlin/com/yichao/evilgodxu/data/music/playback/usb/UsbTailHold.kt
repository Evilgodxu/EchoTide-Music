package com.yichao.evilgodxu.data.music.playback.usb

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 曲末滞留区：始终留住最后 [holdBytes] 字节不下发。
 *
 * 存在的唯一理由是**曲末淡出**：写进环与在飞 URB 的数据改不了，只有当最后一段还留在手里，
 * 才有机会在交给设备之前把增益斜降到零。平时它只是让写出的数据比解码晚一段，长度就是淡出时长。
 *
 * 字节数按整帧给定，故滞留量与写出量都落在帧边界上。只由播放线程使用，不加锁。
 */
internal class UsbTailHold(
    /** 要留住的字节数；为 0 即不滞留，写入立刻交出 */
    val holdBytes: Int,
) {

    /** 写位置即存量，读位置恒为 0（交出前缀后整体前移） */
    private var data: ByteBuffer = allocate(maxOf(holdBytes, 0) + INITIAL_SLACK_BYTES)

    /** 存量字节数 */
    val heldBytes: Int get() = data.position()

    /** 可写出的前缀长度；不足 [holdBytes] 时为 0 */
    val readyBytes: Int get() = (data.position() - holdBytes).coerceAtLeast(0)

    /** 并入一段：source 被整体消费 */
    fun append(source: ByteBuffer) {
        val incoming = source.remaining()
        if (incoming <= 0) return
        ensureCapacity(data.position() + incoming)
        data.put(source)
    }

    /**
     * 可写出前缀的视图。
     * 与内部缓冲共用存储，故写下之后必须用 [consume] 把它交回，不能留到下一块。
     */
    fun readyView(): ByteBuffer = data.duplicate().apply {
        position(0)
        limit(readyBytes)
    }

    /** 前缀已写出若干字节：丢掉它 */
    fun consume(bytes: Int) {
        val applied = bytes.coerceIn(0, readyBytes)
        if (applied <= 0) return
        data.flip()
        data.position(applied)
        data.compact()
    }

    /** 取出全部（曲末淡出用）并清空；返回值与内部存储共用，须立刻消费 */
    fun takeAll(): ByteBuffer {
        val held = data.position()
        val view = data.duplicate().apply {
            position(0)
            limit(held)
        }
        data.clear()
        return view
    }

    fun clear() {
        data.clear()
    }

    private fun ensureCapacity(required: Int) {
        if (required <= data.capacity()) return
        // 翻倍增长，避免每块都搬一次
        val capacity = maxOf(data.capacity() * 2, required)
        val grown = allocate(capacity)
        data.flip()
        grown.put(data)
        data = grown
    }

    private companion object {
        /** 首块的富余：容量至少要容纳一整块解码输出，否则每块都要扩容搬一次 */
        const val INITIAL_SLACK_BYTES = 64 * 1024

        fun allocate(bytes: Int): ByteBuffer =
            ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
    }
}
