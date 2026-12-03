package com.yichao.evilgodxu.ui.component

import androidx.compose.ui.unit.IntSize
import com.yichao.evilgodxu.data.music.model.LyricLine
import com.yichao.evilgodxu.data.music.model.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 歌词渲染读数：填充路径、绘制结算与帧龄三态只看传入的时序 */
class LyricMonitorTest {

    private companion object {
        const val EPS = 1e-4f

        const val NOW_UPTIME_MS = 80_000L

        const val TICK_START_NANOS = 3_000_000_000L

        val timedWords = listOf(LyricWord(startMs = 1_000L, durationMs = 500L, text = "测试"))

        fun line(words: List<LyricWord> = emptyList()): LyricLine =
            LyricLine(timeMs = 1_000L, text = "测试", words = words)

        fun metrics(advance: LyricAdvance): LyricRenderMetrics =
            LyricRenderMetrics(
                state = LyricPanelState(
                    advance = advance,
                    fill = LyricFillMode.WordTimed,
                    positionMs = 12_000L,
                    activeIndex = 3,
                    lineCount = 20,
                    lineChars = 8,
                    lineWords = 3,
                    visibleLines = 7,
                    composedRows = 11,
                    fontSizeSp = 18f,
                    lineSpacingDp = 10f,
                    slotHeightPx = 96,
                    viewport = IntSize(1080, 672),
                    loopStarts = 1,
                ),
                window = null,
            )
    }

    @Test
    fun `无当前行按无歌词计`() {
        assertEquals(LyricFillMode.Empty, lyricFillModeOf(null, wordByWordEnabled = true))
    }

    @Test
    fun `关闭逐字整行着色`() {
        assertEquals(LyricFillMode.WholeLine, lyricFillModeOf(line(timedWords), wordByWordEnabled = false))
    }

    @Test
    fun `行内带词时序按词点亮`() {
        assertEquals(LyricFillMode.WordTimed, lyricFillModeOf(line(timedWords), wordByWordEnabled = true))
    }

    @Test
    fun `行内无词时序按行均分`() {
        assertEquals(LyricFillMode.LineTimed, lyricFillModeOf(line(), wordByWordEnabled = true))
    }

    @Test
    fun `不足一个窗口不结算`() {
        val sampler = LyricFrameSampler()

        sampler.markTick(TICK_START_NANOS)
        sampler.recordDraw(drawNanos = 400_000, nowNanos = TICK_START_NANOS + 9_000_000L)

        assertNull(sampler.lastWindow)
    }

    @Test
    fun `满一个窗口按帧钟结算节奏与耗时`() {
        val sampler = LyricFrameSampler()
        // 每 20ms 一帧，结清第 25 帧时窗口恰好满 500ms
        for (tick in 0..26) {
            val frameNanos = TICK_START_NANOS + tick * 20_000_000L
            sampler.markTick(frameNanos)
            sampler.recordDraw(drawNanos = 600_000, nowNanos = frameNanos + 12_000_000L)
        }

        val settled = requireNotNull(sampler.lastWindow)
        assertEquals(52, settled.framesPerSecond)
        assertEquals(20f, settled.intervalMillis, EPS)
        assertEquals(0.6f, settled.drawMillis, EPS)
        assertEquals(0.6f, settled.drawMillisMax, EPS)
        assertEquals(12f, settled.paintMillis, EPS)
        assertEquals(12f, settled.paintMillisMax, EPS)
    }

    @Test
    fun `一帧内多行绘制累加成一帧成本`() {
        val sampler = LyricFrameSampler()
        for (tick in 0..26) {
            val frameNanos = TICK_START_NANOS + tick * 20_000_000L
            sampler.markTick(frameNanos)
            // 行层各记一笔，落笔延迟取本帧最晚一次
            sampler.recordDraw(200_000, frameNanos + 8_000_000L)
            sampler.recordDraw(300_000, frameNanos + 14_000_000L)
        }

        val settled = requireNotNull(sampler.lastWindow)
        assertEquals(0.5f, settled.drawMillis, EPS)
        assertEquals(0.5f, settled.drawMillisMax, EPS)
        assertEquals(14f, settled.paintMillis, EPS)
    }

    @Test
    fun `未绘制过没有帧龄`() {
        assertEquals(FrameAge.None, lyricFrameAgeOf(null, NO_FRAME_UPTIME, NOW_UPTIME_MS))
        assertEquals(
            FrameAge.None,
            lyricFrameAgeOf(metrics(LyricAdvance.Following), NO_FRAME_UPTIME, NOW_UPTIME_MS),
        )
    }

    @Test
    fun `不推进时帧龄为静止`() {
        val drawn = metrics(LyricAdvance.Paused)

        assertEquals(FrameAge.Still, lyricFrameAgeOf(drawn, NOW_UPTIME_MS, NOW_UPTIME_MS))
        assertEquals(FrameAge.Still, lyricFrameAgeOf(drawn, NOW_UPTIME_MS, NOW_UPTIME_MS + 30_000L))
    }

    @Test
    fun `跟随中按最近一次绘制折算`() {
        val drawn = metrics(LyricAdvance.Following)

        assertEquals(FrameAge.Rolling(17L), lyricFrameAgeOf(drawn, NOW_UPTIME_MS - 17, NOW_UPTIME_MS))
    }
}
