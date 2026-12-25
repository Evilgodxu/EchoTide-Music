package com.yichao.evilgodxu.screens.home.component.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SweepInfoLineTest {

    @Test
    fun `扫掠带两端在画布内单调从左向右推进`() {
        val width = 400f
        val feather = 56f
        var previousStart = -1f
        var previousEnd = -1f
        for (step in 0..20) {
            val (start, end) = sweepBandEdges(step / 20f, feather, width)
            assertTrue(start in 0f..width)
            assertTrue(end in 0f..width)
            assertTrue(start <= end)
            assertTrue(start >= previousStart)
            assertTrue(end >= previousEnd)
            previousStart = start
            previousEnd = end
        }
        assertEquals(400f, previousStart)
        assertEquals(400f, previousEnd)
    }
}
