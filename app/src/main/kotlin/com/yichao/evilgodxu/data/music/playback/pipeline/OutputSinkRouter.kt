package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.core.PcmOutputSink
import com.yichao.evilgodxu.data.music.playback.core.ReroutableOutputSink
import com.yichao.evilgodxu.utils.ignoreFailure
import java.nio.ByteBuffer

/** 输出走哪条路 */
internal enum class OutputRoute {
    /** 系统混音路径（AudioTrack） */
    SHARED,

    /** USB 独占等时输出 */
    USB_EXCLUSIVE,
}

/**
 * 输出选路适配：在共享 [AudioTrackPcmSink] 与 [UsbExclusivePcmSink] 之间二选一。
 *
 * - [configure] 时独占就绪则先试独占（设备接得住该规格），失败退回共享并通知 [onExclusiveFailed]；
 * - 播放中独占开关或设备状态变化时由引擎线程调用 [refreshRoute]，换路用上次规格重配进入方并补起播意图；
 * - 独占写出途中失败就地退回共享并重配同一规格，余量继续写共享端，不把异常抛给引擎；
 * - 换路后新输出的位置从零开始，是否重新定位由调用方决定。
 */
internal class OutputSinkRouter(
    private val shared: PcmOutputSink,
    private val exclusive: PcmOutputSink,
    /** 独占开关已开且设备已接管 */
    private val exclusiveReady: () -> Boolean,
    private val onRouteChanged: (OutputRoute) -> Unit = {},
    /** 独占配置或写出失败（已退回共享）；应用据此决定是否归还设备 */
    private val onExclusiveFailed: (Throwable) -> Unit = {},
    /** 独占建流前试配失败（设备档位接不下该规格或会话不在）；默认与写出失败同样处理 */
    private val onExclusiveUnsupported: (Throwable) -> Unit = onExclusiveFailed,
    /**
     * 离开独占端并拆流之后调用：由持有方归还设备。
     * 必须赶在配置平台输出之前——平台输出要在设备回到系统之后再建立。
     */
    private val onExclusiveStopped: () -> Unit = {},
) : ReroutableOutputSink {

    private var route: OutputRoute = OutputRoute.SHARED

    /** 最近一次配置规格，换路与独占失败退回时都用它重配 */
    private var lastSpec: OutputSpec? = null

    /** 写出端最后收到的起停意图，换路后据此补一次 play */
    private var playRequested = false

    val currentRoute: OutputRoute
        get() = route

    private val active: PcmOutputSink
        get() = if (route == OutputRoute.USB_EXCLUSIVE) exclusive else shared

    override fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding) {
        val spec = OutputSpec(sampleRate, channelCount, encoding)
        lastSpec = spec
        val previous = route
        val ready = exclusiveReady()
        if (ready && configureExclusive(spec)) {
            if (previous != OutputRoute.USB_EXCLUSIVE) switchRoute(previous, OutputRoute.USB_EXCLUSIVE)
            return
        }
        if (previous == OutputRoute.USB_EXCLUSIVE) {
            // 离开独占：先拆流、归还设备，再建平台输出
            route = OutputRoute.SHARED
            // 试配失败时 configureExclusive 已关闭独占端；只有本就是借出状态才调归还钩子
            if (!ready) {
                ignoreFailure { exclusive.close() }
                onExclusiveStopped()
            }
            shared.configure(spec.sampleRate, spec.channelCount, spec.encoding)
            if (playRequested) shared.play()
            onRouteChanged(OutputRoute.SHARED)
        } else {
            shared.configure(spec.sampleRate, spec.channelCount, spec.encoding)
        }
    }

    override fun refreshRoute(): Boolean {
        val spec = lastSpec ?: return false
        return when (route) {
            // 独占正生效且仍就绪：不重配，避免打断当前流
            OutputRoute.USB_EXCLUSIVE -> if (exclusiveReady()) return false else {
                // 离开独占的顺序是硬要求：先拆等时流，再归还接口，最后才建平台输出；
                // 接口归还后内核驱动立即重绑，仍在飞的 URB 会打到已不属于本应用的端点上。
                route = OutputRoute.SHARED
                ignoreFailure { exclusive.close() }
                onExclusiveStopped()
                shared.configure(spec.sampleRate, spec.channelCount, spec.encoding)
                if (playRequested) shared.play()
                onRouteChanged(OutputRoute.SHARED)
                true
            }

            OutputRoute.SHARED -> if (exclusiveReady() && configureExclusive(spec)) {
                switchRoute(OutputRoute.SHARED, OutputRoute.USB_EXCLUSIVE)
                true
            } else {
                false
            }
        }
    }

    override fun takeover(claim: () -> Unit): Boolean {
        // 先停平台输出再取设备：取设备会解绑内核驱动，仍在播的 AudioTrack 会被系统改道到扬声器，
        // 直到换路完成前一直出声
        if (route == OutputRoute.SHARED) ignoreFailure { shared.flush() }
        claim()
        return refreshRoute()
    }

    override fun write(pcm: ByteBuffer, gain: Float): Int {
        if (route != OutputRoute.USB_EXCLUSIVE) return shared.write(pcm, gain)
        return try {
            exclusive.write(pcm, gain)
        } catch (failure: RuntimeException) {
            onExclusiveFailed(failure)
            fallbackToShared(failure)
            shared.write(pcm, gain)
        }
    }

    override fun play() {
        playRequested = true
        active.play()
    }

    override fun pause() {
        playRequested = false
        active.pause()
    }

    override fun flush() = active.flush()

    // 独占端要求位完美直通，不参与淡入淡出；只有共享端承接渐变
    override fun beginFadeOut(durationMs: Int): Int =
        if (route == OutputRoute.USB_EXCLUSIVE) 0 else shared.beginFadeOut(durationMs)

    override fun armFadeIn(durationMs: Int) {
        if (route != OutputRoute.USB_EXCLUSIVE) shared.armFadeIn(durationMs)
    }

    override fun clearFade() {
        if (route != OutputRoute.USB_EXCLUSIVE) shared.clearFade()
    }

    fun dropPendingOutput() {
        if (active is UsbExclusivePcmSink) {
            (active as UsbExclusivePcmSink).flush()
        } else {
            active.flush()
        }
    }

    override fun positionUs(): Long = active.positionUs()

    override fun bufferedFrames(): Long = active.bufferedFrames()

    override fun markEndOfStream() = active.markEndOfStream()

    override fun hasPendingData(): Boolean = active.hasPendingData()

    override fun close() {
        ignoreFailure { shared.close() }
        ignoreFailure { exclusive.close() }
    }

    /** 试配独占：设备档位接不下或会话不在时释放独占端并通知，由调用方退回共享 */
    private fun configureExclusive(spec: OutputSpec): Boolean = try {
        exclusive.configure(spec.sampleRate, spec.channelCount, spec.encoding)
        true
    } catch (failure: RuntimeException) {
        ignoreFailure { exclusive.close() }
        onExclusiveUnsupported(failure)
        false
    }

    /** 进入方已配置好：复位退出方、补起播意图并上报路线变化 */
    private fun switchRoute(previous: OutputRoute, next: OutputRoute) {
        route = next
        when (previous) {
            OutputRoute.SHARED -> ignoreFailure { shared.flush() }
            OutputRoute.USB_EXCLUSIVE -> ignoreFailure { exclusive.close() }
        }
        if (playRequested) active.play()
        onRouteChanged(next)
    }

    /** 独占写到一半失败：按上次规格重配共享端，余量交给共享端续写 */
    private fun fallbackToShared(failure: Throwable) {
        val spec = lastSpec ?: throw failure
        ignoreFailure { exclusive.close() }
        shared.configure(spec.sampleRate, spec.channelCount, spec.encoding)
        route = OutputRoute.SHARED
        if (playRequested) shared.play()
        onRouteChanged(OutputRoute.SHARED)
    }

    private data class OutputSpec(
        val sampleRate: Int,
        val channelCount: Int,
        val encoding: PcmEncoding,
    )
}