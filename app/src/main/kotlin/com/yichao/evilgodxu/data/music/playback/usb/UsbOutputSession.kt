package com.yichao.evilgodxu.data.music.playback.usb

import java.nio.ByteBuffer

/**
 * 独占会话的抽象面：档位查询、采样率协商与零带宽收尾。
 * 生产实现是 [UsbExclusiveDac]，JVM 单测可注入假会话。
 */
internal interface UsbExclusiveSession {
    val formats: List<UsbAudioOutputFormat>

    /** 设备节点 fd，供等时输出建流 */
    val fileDescriptor: Int

    /** 设备声明的采样率档位（描述符并上 UAC2 时钟） */
    fun declaredSampleRates(): List<Int>

    /** 最近一次流就绪时的采样率核验结果；未配置或假会话可为空 */
    val clockVerification: ClockVerification
        get() = ClockVerification.NONE

    /** 让设备按档位与采样率就绪 */
    fun prepareStream(format: UsbAudioOutputFormat, sampleRate: Int): Boolean

    /** 流接口退回零带宽，保持接管 */
    fun idle()
}

/**
 * 一路等时输出流的抽象面：生产实现是 [UsbIsoOutput]，单测可注入内存假流。
 * 语义与 [UsbIsoOutput] 一致：write 返回接纳帧数（负值表示流已终止）并推进缓冲区 position。
 */
internal interface UsbIsoStream {
    val sampleRate: Int
    val subslotBytes: Int
    val bufferFrames: Int

    /** 环容量 + 在飞段，可积压的总帧数 */
    val capacityFrames: Int

    fun write(pcm: ByteBuffer, frames: Int, waitBudgetMs: Int = UsbIsoOutput.WRITE_BUDGET_MS): Int

    fun drain()

    fun flushRing()

    fun setPaused(paused: Boolean)

    fun stop()

    /** 淡出并把连续零电平送到设备上稳定 [silenceMs] 后再返回 */
    fun fadeOutAndSettle(silenceMs: Int, timeoutMs: Int)

    fun stats(): UsbIsoOutput.Stats

    fun close()
}