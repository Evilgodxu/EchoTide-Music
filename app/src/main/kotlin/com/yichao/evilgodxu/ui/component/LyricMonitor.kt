package com.yichao.evilgodxu.ui.component

import androidx.compose.ui.unit.IntSize
import com.yichao.evilgodxu.data.music.model.LyricLine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// 与背景流动同频结算：两条链路的读数能直接对照
private const val LYRIC_SAMPLE_WINDOW_NANOS = 500_000_000L

/** 当前行走哪条渲染路径：按词时序点亮、按行均分点亮或整行着色 */
internal enum class LyricFillMode { WordTimed, LineTimed, WholeLine, Empty }

/** 点亮是否在推进：只有播放中且页面可见才跟随 vsync，其余情况不再重绘 */
internal enum class LyricAdvance { Following, Paused, Hidden }

/** 一个结算窗口的歌词实测：帧钟节奏、行绘制耗时与帧钟到落笔的延迟 */
internal data class LyricFrameWindow(
    val framesPerSecond: Int,
    // 相邻两帧的间隔均值，等于歌词实际跟上的刷新间隔
    val intervalMillis: Float,
    // 每帧累计的行绘制耗时：文字录进画布的时间
    val drawMillis: Float,
    val drawMillisMax: Float,
    // 帧钟到本帧最后一次落笔的延迟，含一次帧调度；无绘制的帧不计入
    val paintMillis: Float,
    val paintMillisMax: Float,
)

/**
 * 歌词版式与工作量：只在组合期才拿得到，随面板重组捕获
 * 速率与帧龄随帧变化，发布时另从采样器现取，避免面板不重组时读数是旧的
 */
internal data class LyricPanelState(
    val advance: LyricAdvance,
    val fill: LyricFillMode,
    // 驱动点亮的绝对位置
    val positionMs: Long,
    val activeIndex: Int,
    val lineCount: Int,
    // 当前行的渲染量：逐字路径下字符数即绘制次数
    val lineChars: Int,
    val lineWords: Int,
    // 视口行数与实际参与组合的行数（可见行 + 上下缓冲）
    val visibleLines: Int,
    val composedRows: Int,
    val fontSizeSp: Float,
    val lineSpacingDp: Float,
    // 单行槽高，滚动按它换算
    val slotHeightPx: Int,
    val viewport: IntSize,
    // 帧钟重启次数：播放态与可见性变化都会重启
    val loopStarts: Int,
)

/** 歌词渲染快照：版式与工作量来自组合，节奏来自绘制记账 */
internal data class LyricRenderMetrics(
    val state: LyricPanelState,
    val window: LyricFrameWindow?,
)

/** 当前行走哪条渲染路径，取决于逐字开关与该行是否带词时序 */
internal fun lyricFillModeOf(line: LyricLine?, wordByWordEnabled: Boolean): LyricFillMode = when {
    line == null -> LyricFillMode.Empty
    !wordByWordEnabled -> LyricFillMode.WholeLine
    line.words.isEmpty() -> LyricFillMode.LineTimed
    else -> LyricFillMode.WordTimed
}

/** 歌词帧龄：不推进时画面本就不重绘，读数没有意义 */
internal fun lyricFrameAgeOf(
    metrics: LyricRenderMetrics?,
    lastFrameUptimeMs: Long,
    nowUptimeMs: Long,
): FrameAge = when {
    metrics == null -> FrameAge.None
    lastFrameUptimeMs == NO_FRAME_UPTIME -> FrameAge.None
    metrics.state.advance != LyricAdvance.Following -> FrameAge.Still
    else -> FrameAge.Rolling(nowUptimeMs - lastFrameUptimeMs)
}

/**
 * 歌词绘制的记账：帧钟换帧时给上一帧结账，行绘制按帧累加，满窗口结算一次
 * 行内 layer 会截住重绘，记账必须落在行里，放在视口外面只数得到整行重排
 * 只在 UI 线程调用，不做并发保护
 */
internal class LyricFrameSampler {

    private var windowStartNanos = 0L
    private var lastTickNanos = 0L
    private var frameStartNanos = 0L
    private var frameDrawNanos = 0L
    private var framePaintNanos = 0L
    private var frameCount = 0
    private var intervalTotalNanos = 0L
    private var drawTotalNanos = 0L
    private var drawMaxNanos = 0L
    private var paintTotalNanos = 0L
    private var paintMaxNanos = 0L
    private var paintCount = 0

    /** 最近一个结算窗口，尚未满窗时为空 */
    var lastWindow: LyricFrameWindow? = null
        private set

    /** 帧钟换帧：先给上一帧结账，再开新帧 */
    fun markTick(frameNanos: Long) {
        closeFrame()
        // 间隔跨窗口累计，故只记相邻两帧时差
        if (lastTickNanos != 0L) intervalTotalNanos += frameNanos - lastTickNanos
        lastTickNanos = frameNanos
        frameStartNanos = frameNanos
    }

    /** 行绘制：同一帧内可多行，耗时累加，落笔延迟取本帧最晚一次 */
    fun recordDraw(drawNanos: Long, nowNanos: Long) {
        frameDrawNanos += drawNanos
        if (frameStartNanos != 0L) {
            framePaintNanos = maxOf(framePaintNanos, nowNanos - frameStartNanos)
        }
    }

    private fun closeFrame() {
        if (frameStartNanos == 0L) return
        frameCount++
        drawTotalNanos += frameDrawNanos
        drawMaxNanos = maxOf(drawMaxNanos, frameDrawNanos)
        if (framePaintNanos > 0L) {
            paintTotalNanos += framePaintNanos
            paintMaxNanos = maxOf(paintMaxNanos, framePaintNanos)
            paintCount++
        }
        if (windowStartNanos == 0L) windowStartNanos = frameStartNanos
        if (frameStartNanos - windowStartNanos >= LYRIC_SAMPLE_WINDOW_NANOS) settle()
        frameDrawNanos = 0
        framePaintNanos = 0
    }

    // 结算取已结清的那一帧作窗口末端，速率与耗时口径一致
    private fun settle() {
        lastWindow = LyricFrameWindow(
            framesPerSecond = (frameCount * 1_000_000_000L / (frameStartNanos - windowStartNanos)).toInt(),
            intervalMillis = averageMillis(intervalTotalNanos, frameCount - 1),
            drawMillis = averageMillis(drawTotalNanos, frameCount),
            drawMillisMax = drawMaxNanos / 1e6f,
            paintMillis = averageMillis(paintTotalNanos, paintCount),
            paintMillisMax = paintMaxNanos / 1e6f,
        )
        windowStartNanos = frameStartNanos
        lastTickNanos = frameStartNanos
        frameCount = 0
        intervalTotalNanos = 0
        drawTotalNanos = 0
        drawMaxNanos = 0
        paintTotalNanos = 0
        paintMaxNanos = 0
        paintCount = 0
    }

    // 单帧时没有间隔可平均
    private fun averageMillis(totalNanos: Long, count: Int): Float =
        if (count <= 0) 0f else totalNanos / 1e6f / count
}

// 歌词渲染发布口：渲染端写入，面板读取；没有歌词视图时清空，读数不会停在上一曲
internal object LyricMonitor {

    private val _metrics = MutableStateFlow<LyricRenderMetrics?>(null)

    val metrics: StateFlow<LyricRenderMetrics?> = _metrics.asStateFlow()

    // 帧钟时刻按帧写入，采样时现取：套进 500ms 的快照会把采样相位算成帧龄
    @Volatile
    var lastFrameUptimeMs: Long = NO_FRAME_UPTIME
        private set

    fun publish(metrics: LyricRenderMetrics?) {
        _metrics.value = metrics
    }

    fun markFrame(uptimeMs: Long) {
        lastFrameUptimeMs = uptimeMs
    }
}
