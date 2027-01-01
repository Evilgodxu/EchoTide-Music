package com.yichao.evilgodxu.feature.home.component.search

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchBottomClearanceTest {

    @Test
    fun `键盘收起且导航栏可见时按导航高度加图标内缩`() {
        assertEquals(56.dp, searchBottomClearance(48.dp, 0.dp))
        assertEquals(55.dp, searchBottomClearance(47.dp, 0.dp))
    }

    @Test
    fun `键盘收起且手势导航时取最小留白加图标内缩`() {
        assertEquals(32.dp, searchBottomClearance(0.dp, 0.dp))
        assertEquals(32.dp, searchBottomClearance(16.dp, 0.dp))
        assertEquals(38.dp, searchBottomClearance(30.dp, 0.dp))
    }

    @Test
    fun `键盘弹出时只留 8dp 贴键盘间距`() {
        assertEquals(8.dp, searchBottomClearance(48.dp, 280.dp))
        assertEquals(8.dp, searchBottomClearance(20.dp, 320.dp))
    }
}
