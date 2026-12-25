package com.yichao.evilgodxu.data.music.playback.usb

import com.yichao.evilgodxu.data.music.playback.audio.PlaybackBufferPolicy
import java.io.Closeable
import java.nio.ByteBuffer

/**
 * 自写 usbfs 等时输出。
 * Java USB API 不支持等时传输。
 */
internal object UsbIsoNative {
    init {
        System.loadLibrary("echotide_usb_iso")
    }

    /** 建流；返回句柄，失败返回 0 */
    external fun open(
        fd: Int,
        outEndpoint: Int,
        frameBytes: Int,
        maxPacketBytes: Int,
        feedbackEndpoint: Int,
        feedbackMaxPacketBytes: Int,
        sampleRate: Int,
        interval: Int,
        packetsPerUrb: Int,
        urbCount: Int,
        inFlightTargetMs: Int,
        ringBytes: Int,
        subslotBytes: Int,
    ): Long

    /** 写入，最多等 waitBudgetMs 毫秒；返回接纳字节数，为负表示输出已终止 */
    external fun write(
        handle: Long,
        pcm: ByteBuffer,
        offset: Int,
        bytes: Int,
        waitBudgetMs: Int,
    ): Int

    external fun drain(handle: Long)

    /** 作废环内数据并清零帧计数，不动端点 */
    external fun flushRing(handle: Long)

    /** 暂停/恢复送流，暂停期间环内数据保留 */
    external fun setPaused(handle: Long, paused: Boolean)

    external fun stop(handle: Long)

    /** 淡出并把连续零电平送到设备上稳定 silenceMs 后再返回；停流或改采样率前用 */
    external fun fadeOutAndSettle(handle: Long, silenceMs: Int, timeoutMs: Int)

    external fun close(handle: Long)

    /** 填入复用数组：已送出帧数、欠载次数、传输丢失统计与负载审计状态 */
    external fun stats(handle: Long, out: LongArray)
}

/**
 * 一路等时输出，直送 USB 解码器。
 *
 * 建流前须已接管设备并选好备用设置。
 * 原生调用都在播放线程，close 后不得再调用。
 */
internal class UsbIsoOutput private constructor(
    private val handle: Long,
    /** 每帧字节 = 声道数 × 子槽字节数 */
    private val frameBytes: Int,
    override val sampleRate: Int,
    val channels: Int,
    override val subslotBytes: Int,
    /**
     * 环形缓冲容量帧数，建流后不再变。
     * 写侧一律填满，故环内水位以它为上限。
     */
    override val bufferFrames: Int,
) : Closeable, UsbIsoStream {

    /**
     * 本层总共能积压的未播帧数：环容量 + 在飞段。
     *
     * 在飞段（已进内核的 URB）不在环上，环满时存量会超过环容量；两者之差正是在飞时长。
     * 容量按本值报，存量才不会显得比容量还大。
     */
    override val capacityFrames: Int
        get() = bufferFrames + sampleRate * IN_FLIGHT_TARGET_MS / 1000

    /** 关停在播放线程，其他线程可能正读容量 */
    @Volatile
    private var closed = false

    /** 统计回填的复用数组：渲染时序每轮会问几次，不该每次新建 */
    private val statsValues = LongArray(STATS_VALUE_COUNT)

    /**
     * 写入若干帧，返回接纳帧数，负值表示已终止。
     *
     * 最多等 [waitBudgetMs]，写不进的部分交回调用方下一轮再喂——media3 的 handleBuffer 不得阻塞。
     * 只接受直接缓冲，避免额外拷贝。
     */
    override fun write(pcm: ByteBuffer, frames: Int, waitBudgetMs: Int): Int {
        if (closed) return -1
        if (frames <= 0) return 0
        val bytes = frames * frameBytes
        val accepted = UsbIsoNative.write(handle, pcm, pcm.position(), bytes, waitBudgetMs)
        if (accepted < 0) return -1
        pcm.position(pcm.position() + accepted)
        return accepted / frameBytes
    }

    /** 等到已写入的数据全部送出设备 */
    override fun drain() {
        if (!closed) UsbIsoNative.drain(handle)
    }

    /**
     * 作废环内未送出的数据并清零帧计数，端点不动。
     * 换曲只丢本层未交出的一段，免重开
     * 在飞 URB 仍会送出，调用方的记账清零须同时发生。
     */
    override fun flushRing() {
        if (!closed) UsbIsoNative.flushRing(handle)
    }

    /**
     * 暂停期间改走静音填充。
     * 取走环里未播出的部分会让媒体3 判空。
     * 解除暂停时由原生层唤醒等在环上的播放线程，调用方不必再补通知。
     */
    override fun setPaused(paused: Boolean) {
        if (!closed) UsbIsoNative.setPaused(handle, paused)
    }

    override fun stop() {
        if (!closed) UsbIsoNative.stop(handle)
    }

    override fun fadeOutAndSettle(silenceMs: Int, timeoutMs: Int) {
        if (!closed) UsbIsoNative.fadeOutAndSettle(handle, silenceMs, timeoutMs)
    }

    override fun stats(): Stats {
        if (closed) return Stats(framesPlayed = 0, underruns = 0)
        UsbIsoNative.stats(handle, statsValues)
        val values = statsValues
        return Stats(
            framesPlayed = values[0],
            underruns = values[1],
            lostFrames = values[2],
            shortPackets = values[3],
            zeroPackets = values[4],
            failedUrbs = values[5],
            transportUnverified = values[6] != 0L,
            payloadVerified = values[7] != 0L,
            payloadConstantMs = values[8],
        )
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        UsbIsoNative.close(handle)
    }

    data class Stats(
        /** 已由主机侧送出的帧数，播放位置与欠载判定都取它 */
        val framesPlayed: Long,
        val underruns: Long,
        /** 未被设备如实收走的帧数：短包、零包与整条错误 URB 合计 */
        val lostFrames: Long = 0,
        val shortPackets: Long = 0,
        val zeroPackets: Long = 0,
        val failedUrbs: Long = 0,
        /** 本条流出现过任何传输丢失；新建流才清零 */
        val transportUnverified: Boolean = false,
        /** 线上负载审计已通过（真实音频非恒定） */
        val payloadVerified: Boolean = false,
        /** 负载审计连续失败时长，毫秒；0 表示当前通过或尚无判断 */
        val payloadConstantMs: Long = 0,
    )

    companion object {
        /** 每个 URB 承载的服务间隔数；对齐 Flick 的 16ms（1ms 服务间隔下） */
        private const val PACKETS_PER_URB = 16

        /** 在飞 URB 数量；对齐 Flick 的 8 个槽位 */
        private const val MIN_URB_COUNT = 8

        /** 在飞段目标 128ms，对齐 Flick 的 16×8 队列；用于吸收线程调度误期 */
        private const val IN_FLIGHT_TARGET_MS = 128

        /**
         * 单次写入的等待预算。
         *
         * 渲染侧的唤醒间隔下限是 10ms，本值留在它之内：环满时到此即交回余量，播放线程不被扣住。
         */
        const val WRITE_BUDGET_MS = 8

        /** 原生统计回填的字段数 */
        private const val STATS_VALUE_COUNT = 9

        /**
         * 按格式与采样率建流，失败返回 null。
         * 投不进 URB 也算失败。
         */
        fun create(
            deviceFd: Int,
            format: UsbAudioOutputFormat,
            sampleRate: Int,
        ): UsbIsoOutput? {
            if (format.formatTag != PCM_FORMAT_TAG) return null
            val frameBytes = format.frameBytes
            // 环按共用容量建满：这是「被饿住时还能熬多久」的那段余量，同时也是写侧水位。
            // 环长建流后改不了（改它只能拆流重建，会让设备重锁时钟），故一次定下
            val ringFrames = maxOf(
                PlaybackBufferPolicy.bufferFrames(sampleRate),
                sampleRate * IN_FLIGHT_TARGET_MS / 1000,
            )
            val ringBytes = frameBytes * ringFrames
            val handle = UsbIsoNative.open(
                fd = deviceFd,
                outEndpoint = format.endpointAddress,
                frameBytes = frameBytes,
                maxPacketBytes = format.maxPacketBytes,
                feedbackEndpoint = format.feedbackEndpoint,
                feedbackMaxPacketBytes = format.feedbackMaxPacketBytes,
                sampleRate = sampleRate,
                interval = format.interval,
                packetsPerUrb = PACKETS_PER_URB,
                urbCount = MIN_URB_COUNT,
                inFlightTargetMs = IN_FLIGHT_TARGET_MS,
                ringBytes = ringBytes,
                subslotBytes = format.subslotBytes,
            )
            if (handle == 0L) return null
            return UsbIsoOutput(
                handle = handle,
                frameBytes = frameBytes,
                sampleRate = sampleRate,
                channels = format.channels,
                subslotBytes = format.subslotBytes,
                bufferFrames = ringBytes / frameBytes,
            )
        }

        /** 格式标签中表示 PCM（Type I）的取值 */
        private const val PCM_FORMAT_TAG = 1
    }
}
