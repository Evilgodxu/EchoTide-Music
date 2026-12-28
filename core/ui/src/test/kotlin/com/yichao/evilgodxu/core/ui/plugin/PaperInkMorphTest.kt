package com.yichao.evilgodxu.core.ui.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class PaperInkMorphTest {

    @Test
    fun `时间曲线按一点三次方加速且两端归位`() {
        assertEquals(0f, paperMorphCurveT(0f))
        assertEquals(1f, paperMorphCurveT(1f))
        assertEquals(0.5f.toDouble().pow(1.3).toFloat(), paperMorphCurveT(0.5f), 1e-4f)
        assertTrue(paperMorphCurveT(0.5f) < 0.5f)
    }

    @Test
    fun `新墨迟到系数文字大于图片且进场滞后于离场`() {
        assertEquals(1.25f, paperMorphArriveLag(false))
        assertEquals(1.04f, paperMorphArriveLag(true))
        assertEquals(0.5f, paperMorphTk(0.5f, leaving = true, picture = false))
        assertEquals(0.625f, paperMorphTk(0.5f, leaving = false, picture = false))
        assertEquals(1f, paperMorphTk(1f, leaving = false, picture = false))
        assertEquals(0f, paperMorphTk(0f, leaving = false, picture = true))
    }

    @Test
    fun `离场层到 t 等于一隐藏而进场层按滞后系数提前消失`() {
        assertFalse(paperMorphGone(leaving = true, t = 0.99f, picture = false))
        assertTrue(paperMorphGone(leaving = true, t = 1f, picture = false))
        assertFalse(paperMorphGone(leaving = false, t = 0.79f, picture = false))
        assertTrue(paperMorphGone(leaving = false, t = 0.8f, picture = false))
        assertFalse(paperMorphGone(leaving = false, t = 0.96f, picture = true))
        assertTrue(paperMorphGone(leaving = false, t = 1f, picture = true))
        assertFalse(paperMorphGone(leaving = false, t = 0f, picture = false))
    }

    @Test
    fun `外扩画布文字与图片都随扩散范围增大`() {
        assertEquals(28f, paperMorphBleedDp(picture = false, spread = 1f))
        assertEquals(80f, paperMorphBleedDp(picture = true, spread = 1f))
        assertTrue(paperMorphBleedDp(picture = false, spread = 2f) > paperMorphBleedDp(picture = false, spread = 1f))
        assertTrue(paperMorphBleedDp(picture = true, spread = 2f) > paperMorphBleedDp(picture = true, spread = 1f))
    }

    @Test
    fun `扩散半径图片取短边比例文字加基础量且不超过画布容量上限`() {
        val density = 3f
        val padPx = 80f * density
        // 图片：0.08 × 短边
        assertEquals(300f * 0.08f, paperMorphSpreadPx(picture = true, elementWidth = 300f, elementHeight = 400f, spread = 1f, padPx = padPx, density = density), 1e-3f)
        // 文字：2dp + 0.25 × 短边；高度 40px 决定短边
        assertEquals(2f * density + 40f * 0.25f, paperMorphSpreadPx(picture = false, elementWidth = 800f, elementHeight = 40f, spread = 1f, padPx = padPx, density = density), 1e-3f)
        // 上限为外扩画布的 45%
        val capped = paperMorphSpreadPx(picture = true, elementWidth = 4000f, elementHeight = 4000f, spread = 2f, padPx = padPx, density = density)
        assertEquals(padPx * 0.45f, capped, 1e-3f)
        // 扩散范围为 0 时无位移
        assertEquals(0f, paperMorphSpreadPx(picture = true, elementWidth = 300f, elementHeight = 300f, spread = 0f, padPx = padPx, density = density))
    }

    @Test
    fun `收尾淡出在终点归零且增益保持模糊笔画完整`() {
        assertEquals(1f, paperMorphGain(0f))
        assertEquals(2.6f, paperMorphGain(1f))
        assertEquals(1f, paperMorphEndFade(0f))
        assertEquals(0f, paperMorphEndFade(1f))
        assertTrue(paperMorphEndFade(0.9f) < paperMorphEndFade(0.7f))
    }

    @Test
    fun `封面色粉跳过矩形登记按内容变化递增版本并在释放后清空`() {
        val owner = Any()
        try {
            val snapshotBefore = PaperTonerCoverRects.snapshot().toSet()
            val v0 = PaperTonerCoverRects.version
            PaperTonerCoverRects.set(owner, androidx.compose.ui.geometry.Rect(0f, 0f, 10f, 10f))
            assertEquals(v0 + 1, PaperTonerCoverRects.version)
            assertTrue(owner in PaperTonerCoverRects.snapshotOwnersForTest())
            // 同一矩形重复登记不触发重建
            PaperTonerCoverRects.set(owner, androidx.compose.ui.geometry.Rect(0f, 0f, 10f, 10f))
            assertEquals(v0 + 1, PaperTonerCoverRects.version)
            PaperTonerCoverRects.remove(owner)
            assertEquals(v0 + 2, PaperTonerCoverRects.version)
            assertEquals(snapshotBefore, PaperTonerCoverRects.snapshot().toSet())
            // 移除不存在的登记不递增
            PaperTonerCoverRects.remove(owner)
            assertEquals(v0 + 2, PaperTonerCoverRects.version)
        } finally {
            PaperTonerCoverRects.remove(owner)
        }
    }

    @Test
    fun `模糊半径文字无上限图片钳到一点六倍密度且关闭模糊时为零`() {
        assertEquals(6f, paperMorphBlurPx(1f, picture = false, density = 1f, blur = true), 1e-4f)
        assertEquals(1.6f, paperMorphBlurPx(1f, picture = true, density = 1f, blur = true), 1e-4f)
        assertEquals(0f, paperMorphBlurPx(0.5f, picture = false, density = 3f, blur = false))
        assertEquals(0f, paperMorphBlurPx(0f, picture = false, density = 3f, blur = true))
    }
}