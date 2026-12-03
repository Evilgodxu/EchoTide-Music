package com.yichao.evilgodxu.ui.component

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

/** 帧龄三态：流动按毫秒计，关掉流动后不再增长；帧时刻独立于 500ms 结算快照 */
class FrameAgeTest {

    private companion object {
        const val NOW_MS = 90_000L

        fun metrics(flowEnabled: Boolean): FlowMetrics = FlowMetrics(
            flowEnabled = flowEnabled,
            pageActive = true,
            cover = CoverReadiness.Ready,
            viewport = IntSize(1080, 2400),
            frameSize = IntSize(67, 150),
            tone = null,
            dimScale = 1f,
            anchorHueDeg = null,
            blurRadius = 11,
            window = null,
            loopStarts = 1,
        )
    }

    @Test
    fun `未出帧时没有帧龄可算`() {
        assertEquals(FrameAge.None, frameAgeOf(null, NOW_MS - 5, NOW_MS))
        assertEquals(FrameAge.None, frameAgeOf(metrics(flowEnabled = true), NO_FRAME_UPTIME, NOW_MS))
    }

    @Test
    fun `流动中按最近一帧折算毫秒`() {
        val age = frameAgeOf(metrics(flowEnabled = true), NOW_MS - 16, NOW_MS)

        assertEquals(FrameAge.Rolling(16L), age)
    }

    @Test
    fun `关闭流动后帧龄不再随时刻增长`() {
        val early = frameAgeOf(metrics(flowEnabled = false), NOW_MS, NOW_MS)
        val late = frameAgeOf(metrics(flowEnabled = false), NOW_MS, NOW_MS + 60_000L)

        assertEquals(FrameAge.Still, early)
        assertEquals(FrameAge.Still, late)
    }

    @Test
    fun `帧龄取自现取帧时刻而非滞后一窗的快照`() {
        // 结算窗口与面板同频，相位漂移时若搭快照里的帧时刻，读数会在 0 与 500ms 之间跳
        val stale = frameAgeOf(metrics(flowEnabled = true), NOW_MS - 500, NOW_MS)
        val fresh = frameAgeOf(metrics(flowEnabled = true), NOW_MS - 4, NOW_MS)

        assertEquals(FrameAge.Rolling(500L), stale)
        assertEquals(FrameAge.Rolling(4L), fresh)
    }

    @Test
    fun `只有上报权持有者能改写帧时刻`() {
        val lower = Any()
        val upper = Any()
        try {
            FlowMonitor.claim(lower)
            FlowMonitor.markFrame(lower, NOW_MS)
            assertEquals(NOW_MS, FlowMonitor.lastFrameUptimeMs)

            // 上层压过之后，被盖住的层再怎么出帧也不该动读数
            FlowMonitor.claim(upper)
            FlowMonitor.markFrame(lower, NOW_MS + 1_000L)
            assertEquals(NOW_MS, FlowMonitor.lastFrameUptimeMs)

            FlowMonitor.markFrame(upper, NOW_MS + 2_000L)
            assertEquals(NOW_MS + 2_000L, FlowMonitor.lastFrameUptimeMs)
        } finally {
            // 归还上报权并把帧时刻清回未出帧，避免污染同进程内的后续用例
            val cleanup = Any()
            FlowMonitor.claim(cleanup)
            FlowMonitor.markFrame(cleanup, NO_FRAME_UPTIME)
            FlowMonitor.release(cleanup)
            FlowMonitor.release(upper)
            FlowMonitor.release(lower)
        }
    }
}
