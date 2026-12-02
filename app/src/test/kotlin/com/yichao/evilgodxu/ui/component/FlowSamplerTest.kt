package com.yichao.evilgodxu.ui.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// 窗口结算只看传入的时序，与真实时间无关
class FlowSamplerTest {

    @Test
    fun `不足一个窗口不结算`() {
        val sampler = FlowSampler()

        val window = sampler.recordFrame(
            renderNanos = 5_000_000,
            pipelineNanos = 8_000_000,
            phaseMillis = 16,
            nowNanos = 1_000_000_000L,
        )

        assertNull(window)
    }

    @Test
    fun `满一个窗口按实际出帧结算速率与耗时`() {
        val sampler = FlowSampler()
        val start = 5_000_000_000L
        var window: FlowWindow? = null
        // 每 20ms 出一帧，26 帧恰好跨 500ms 窗口
        for (frame in 0..25) {
            window = sampler.recordFrame(
                renderNanos = 7_000_000,
                pipelineNanos = 10_000_000,
                phaseMillis = frame * 20L,
                nowNanos = start + frame * 20_000_000L,
            ) ?: window
        }

        val settled = requireNotNull(window)
        // 速率按秒折算，窗口只有 500ms
        assertEquals(52, settled.framesPerSecond)
        assertEquals(20f, settled.intervalMillis, 0.05f)
        assertEquals(7f, settled.renderMillis, 0.05f)
        assertEquals(7f, settled.renderMillisMax, 0.05f)
        assertEquals(10f, settled.pipelineMillis, 0.05f)
        assertEquals(500L, settled.phaseMillis)
    }

    @Test
    fun `掉到半帧率时间隔翻倍`() {
        val sampler = FlowSampler()
        val start = 5_000_000_000L
        var window: FlowWindow? = null
        // 每 50ms 才出一帧：高刷屏上掉帧的样子
        for (frame in 0..10) {
            window = sampler.recordFrame(
                renderNanos = 12_000_000,
                pipelineNanos = 14_000_000,
                phaseMillis = frame * 50L,
                nowNanos = start + frame * 50_000_000L,
            ) ?: window
        }

        val settled = requireNotNull(window)
        assertEquals(22, settled.framesPerSecond)
        assertEquals(50f, settled.intervalMillis, 0.05f)
    }

    @Test
    fun `结算后重开窗口`() {
        val sampler = FlowSampler()
        val start = 5_000_000_000L
        sampler.recordFrame(1_000_000, 2_000_000, 0, start)
        requireNotNull(sampler.recordFrame(1_000_000, 2_000_000, 20, start + 1_000_000_000L))

        val next = sampler.recordFrame(1_000_000, 2_000_000, 40, start + 1_001_000_000L)

        assertNull(next)
    }
}
