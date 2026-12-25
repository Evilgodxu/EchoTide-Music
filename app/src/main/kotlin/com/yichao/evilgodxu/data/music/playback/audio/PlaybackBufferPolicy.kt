package com.yichao.evilgodxu.data.music.playback.audio
import kotlin.math.max
import kotlin.math.min

/**
 * 两条输出路径（系统混音、USB 独占）共用的缓冲容量与起播阈值口径。
 *
 * 容量两条路共用；起播阈值只在平台路径成立——独占路的等时端点起送后停不下来，欠载没有可对齐的回升点。
 *
 * 两件事分开定，不再共用一个「容量的几分之几」：
 *
 * - **容量**决定能熬多久的调度空窗。实测（Xiaomi 2107119DC / Android 14）：别的应用下大文件时播放线程
 *   单次可被饿住 150–312ms，平常每秒只等 7–19ms。同一台机上的音频调度组 `audio-app` 与实时策略只对
 *   system 开放，应用侧写不进去，故这条只能靠缓冲兜：三条路径统一取 500ms，是实测最坏值的约 1.6 倍。
 *   平台路径的音频轨同样跑在被饿的那条线程上，故不再单独取 80ms。
 * - **起播阈值**决定抽空之后要灌回多少才重新出声。它若仍按容量比例取（原先是一半），容量一放大，
 *   恢复出声就要多等 250ms——从「顿一下」变成「顿一下之后还要静一段」。故把它固定成与时短无关的小值，
 *   容量只负责熬空窗，不参与起播判断。
 *
 * 容量大不拖慢起播：起播要等的是阈值，不是容量。代价在反面——暂停与跳转要排空的那一段跟着变长，
 * 响应随之变慢。这是拿延迟换抗饿，不是白拿。
 */
internal object PlaybackBufferPolicy {

    /**
     * 缓冲容量 500ms。
     *
     * 独占环建流后改不了（改它只能拆流重建，会让设备重锁时钟），故一次建满，写侧也一律填满，不另设水位；
     * 音频轨的容量由平台按 HAL 上限决定，申请值可能被钳制，实际值以 `bufferSizeInFrames` 为准
     * （音频信息面板的「当前缓冲」读的就是它）。
     */
    const val BUFFER_MS = 500

    /**
     * 起播与欠载恢复的阈值（毫秒），与容量无关。
     *
     * 只对平台路径生效：它落在音频轨的起播阈值上，由平台在灌够之前不出声。独占路没有对应机制，
     * 端点一旦起送就停不下来，欠载只能靠环内存量避免，恢复时也无从等一个回升点。
     *
     * 取 40ms 的依据是「一次 write 送多少」而不是容量比例：解码器一次交给 sink 的 PCM 实测约 135ms
     * 一段，第一批数据进来就远超这个阈值，故起播几乎不必额外等；被抽干之后灌到 40ms 即可恢复，
     * 比按容量比例算（容量 500ms 时是 250ms）快六倍。
     *
     * 敢压到这么低的前提是本应用的上游不缺数：实测到不了欠载，缺的一直是 CPU 调度时间。
     * 若日后出现「一出声又顿」，先看这是不是阈值压得过浅，再考虑调回 60~80ms。
     */
    const val START_THRESHOLD_MS = 40

    /** 按容量与采样率换算帧数 */
    fun bufferFrames(sampleRate: Int): Int = sampleRate * BUFFER_MS / 1000

    /** 起播阈值按固定时长折算帧数；容量不足时退回容量本身，至少 1 帧 */
    fun startThresholdFrames(grantedFrames: Int, sampleRate: Int): Int {
        if (sampleRate <= 0) return max(1, grantedFrames / 2)
        val wanted = sampleRate * START_THRESHOLD_MS / 1000
        return max(1, min(wanted, grantedFrames))
    }

    /** 按容量申请缓冲字节数，不低于平台下限 */
    fun trackBufferBytes(minBufferSizeInBytes: Int, pcmFrameSize: Int, sampleRate: Int): Int =
        max(minBufferSizeInBytes, bufferFrames(sampleRate) * pcmFrameSize)
}
