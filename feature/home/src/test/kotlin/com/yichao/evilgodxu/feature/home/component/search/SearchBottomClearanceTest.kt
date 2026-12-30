package com.yichao.evilgodxu.feature.home.component.search

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchBottomClearanceTest {

    @Test
    fun `键盘收起且三键导航时对齐播放控制栏图标下沿预留56dp`() {
        assertEquals(56.dp, searchBottomClearance(true, 0.dp, 0.dp))
        assertEquals(56.dp, searchBottomClearance(true, 47.dp, 0.dp))
    }

    @Test
    fun `键盘收起且全面屏手势时取播放页净空加图标内缩`() {
        assertEquals(32.dp, searchBottomClearance(false, 0.dp, 0.dp))
        assertEquals(32.dp, searchBottomClearance(false, 16.dp, 0.dp))
        assertEquals(38.dp, searchBottomClearance(false, 30.dp, 0.dp))
    }

    @Test
    fun `键盘弹出时只留8dp贴键盘间距`() {
        assertEquals(8.dp, searchBottomClearance(true, 48.dp, 280.dp))
        assertEquals(8.dp, searchBottomClearance(false, 20.dp, 320.dp))
    }
}
