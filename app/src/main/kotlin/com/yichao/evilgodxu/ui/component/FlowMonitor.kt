package com.yichao.evilgodxu.ui.component

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// 结算窗口取 500ms：与监控刷新同频，高刷掉帧一眼可见，又不至于逐帧抖动
private const val FLOW_SAMPLE_WINDOW_NANOS = 500_000_000L

/** 封面取图进度：没有封面就不出帧，面板据此解释停摆 */
internal enum class CoverReadiness { Ready, Loading, Missing, Skipped }

/**
 * 背景流动链路快照：参数随状态即时上报，速率取自最近一个窗口
 * 空窗口表示这段时间没有出帧，面板据此区分「慢」与「没在跑」
 */
internal data class FlowMetrics(
    val flowEnabled: Boolean,
    // 承载页是否活跃：被覆盖层压住时停摆
    val pageActive: Boolean,
    val cover: CoverReadiness,
    val viewport: IntSize,
    val frameSize: IntSize,
    // 当前底色、按明度算出的压暗系数与色相锚定值（空表示近灰不锚定）
    val tone: Color?,
    val dimScale: Float,
    val anchorHueDeg: Float?,
    val blurRadius: Int,
    val window: FlowWindow?,
    // 渲染循环启动次数：组合被反复重建时这里会涨
    val loopStarts: Int,
)

/**
 * 帧龄读数：流动时按毫秒计
 * 关掉流动后画面停在首帧，帧本就不再推进，读数只会一直增长而没有含义
 * 面板据此显示「静止」，日志写 still，与真正的停摆区分开
 */
internal sealed interface FrameAge {
    /** 流动中：最近一帧距今的毫秒数 */
    data class Rolling(val millis: Long) : FrameAge

    /** 流动已关：停在首帧 */
    data object Still : FrameAge

    /** 从未出帧：无曲目、无封面或未铺帧 */
    data object None : FrameAge
}

/** 采样时刻与帧时刻都由调用方给出，读数可脱离系统时钟验证 */
internal fun frameAgeOf(
    render: FlowMetrics?,
    lastFrameUptimeMs: Long,
    nowUptimeMs: Long,
): FrameAge = when {
    render == null -> FrameAge.None
    lastFrameUptimeMs == NO_FRAME_UPTIME -> FrameAge.None
    !render.flowEnabled -> FrameAge.Still
    else -> FrameAge.Rolling(nowUptimeMs - lastFrameUptimeMs)
}

/** 一个结算窗口的实测：速率、间隔、耗时与相位 */
internal data class FlowWindow(
    val framesPerSecond: Int,
    // 相邻帧间隔均值，等于这条循环实际跟上的刷新间隔
    val intervalMillis: Float,
    val renderMillis: Float,
    val renderMillisMax: Float,
    val pipelineMillis: Float,
    val pipelineMillisMax: Float,
    val phaseMillis: Long,
)

// 监控发布口：渲染端写入，面板读取；开关关闭时无人订阅，写入即落地无额外开销
internal object FlowMonitor {

    private val _metrics = MutableStateFlow<FlowMetrics?>(null)

    val metrics: StateFlow<FlowMetrics?> = _metrics.asStateFlow()

    // 上报权：首页、歌单页与横屏轮播各自都有背景，只有最上层那条负责上报
    // 后申报者压过先申报者，退出即归还，读数才不会在多层之间互踩
    // 只在组合线程访问
    private val claims = ArrayList<Any>()

    fun claim(token: Any) {
        claims.remove(token)
        claims += token
    }

    fun release(token: Any) {
        claims.remove(token)
    }

    fun isOwner(token: Any): Boolean = claims.lastOrNull() === token

    fun publish(metrics: FlowMetrics) {
        _metrics.value = metrics
    }

    // 最近一帧完成的时刻（uptime）：速率与参数按 500ms 一窗交账，
    // 帧龄若搭这份快照会整整滞后一窗（面板与结算同频，相位漂移时读数在 0 与 500ms 之间跳），
    // 故单独成口，采样时现取
    @Volatile
    var lastFrameUptimeMs: Long = NO_FRAME_UPTIME
        private set

    /** 只有上报权的持有者能改写帧时刻，多层背景不会互踩 */
    fun markFrame(token: Any, uptimeMs: Long) {
        if (isOwner(token)) lastFrameUptimeMs = uptimeMs
    }
}

/**
 * 一个结算窗口的记账：逐帧记录耗时与间隔，满窗口由渲染端取走结算值
 * 只在一条渲染循环内访问，不做并发保护
 */
internal class FlowSampler {

    private var windowStartNanos = 0L
    private var lastFrameNanos = 0L
    private var frameCount = 0
    private var intervalTotalNanos = 0L
    private var renderTotalNanos = 0L
    private var renderMaxNanos = 0L
    private var pipelineTotalNanos = 0L
    private var pipelineMaxNanos = 0L

    /** 记一帧；满一个窗口返回结算结果，并把计数清零重开窗口 */
    fun recordFrame(
        renderNanos: Long,
        pipelineNanos: Long,
        phaseMillis: Long,
        nowNanos: Long,
    ): FlowWindow? {
        frameCount++
        // 间隔跨窗口累计，故只记相邻帧时差
        if (lastFrameNanos != 0L) intervalTotalNanos += nowNanos - lastFrameNanos
        lastFrameNanos = nowNanos
        renderTotalNanos += renderNanos
        renderMaxNanos = maxOf(renderMaxNanos, renderNanos)
        pipelineTotalNanos += pipelineNanos
        pipelineMaxNanos = maxOf(pipelineMaxNanos, pipelineNanos)
        if (windowStartNanos == 0L) windowStartNanos = nowNanos
        val elapsedNanos = nowNanos - windowStartNanos
        if (elapsedNanos < FLOW_SAMPLE_WINDOW_NANOS) return null
        val window = FlowWindow(
            framesPerSecond = perSecond(frameCount, elapsedNanos),
            intervalMillis = averageMillis(intervalTotalNanos, frameCount - 1),
            renderMillis = averageMillis(renderTotalNanos, frameCount),
            renderMillisMax = renderMaxNanos / 1e6f,
            pipelineMillis = averageMillis(pipelineTotalNanos, frameCount),
            pipelineMillisMax = pipelineMaxNanos / 1e6f,
            phaseMillis = phaseMillis,
        )
        windowStartNanos = nowNanos
        frameCount = 0
        intervalTotalNanos = 0
        renderTotalNanos = 0
        renderMaxNanos = 0
        pipelineTotalNanos = 0
        pipelineMaxNanos = 0
        return window
    }

    // 窗口时长略长于一个结算窗口，按实际时长换算
    private fun perSecond(count: Int, elapsedNanos: Long): Int =
        (count * 1_000_000_000L / elapsedNanos).toInt()

    // 单帧时没有间隔可平均
    private fun averageMillis(totalNanos: Long, count: Int): Float =
        if (count <= 0) 0f else totalNanos / 1e6f / count
}
