package com.yichao.evilgodxu.feature.home.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonariaQueueHeightTest {

    @Test
    fun `未展开搜索时面板高度比例为一半`() {
        assertEquals(0.5f, paperQueueTargetFraction(searchExpanded = false))
    }

    @Test
    fun `键盘曾弹出再收起后收起搜索并恢复一半高度`() {
        var expanded = true
        var sawIme = false
        val imeSequence = listOf(true, false)
        for (imeVisible in imeSequence) {
            if (imeVisible) {
                sawIme = true
            } else if (shouldCollapseQueueSearchForIme(expanded, sawIme, imeVisible)) {
                expanded = false
                sawIme = false
            }
        }
        assertFalse(expanded)
        assertEquals(0.5f, paperQueueTargetFraction(expanded))
    }

    @Test
    fun `键盘尚未弹出完成前不误收起搜索`() {
        assertFalse(shouldCollapseQueueSearchForIme(true, sawImeVisible = false, imeVisible = false))
        assertTrue(shouldCollapseQueueSearchForIme(true, sawImeVisible = true, imeVisible = false))
    }

    @Test
    fun `搜索收起状态下面板高度目标不随键盘变化`() {
        assertEquals(0.5f, paperQueueTargetFraction(searchExpanded = false))
        assertEquals(0.85f, paperQueueTargetFraction(searchExpanded = true))
    }
}
