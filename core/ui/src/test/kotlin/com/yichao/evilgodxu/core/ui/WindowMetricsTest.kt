package com.yichao.evilgodxu.core.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class WindowMetricsTest {

    @Test
    fun `宽度按官方五档断点分档`() {
        assertEquals(AppWindowWidthClass.Compact, appWindowWidthClass(0f))
        assertEquals(AppWindowWidthClass.Compact, appWindowWidthClass(599.9f))
        assertEquals(AppWindowWidthClass.Medium, appWindowWidthClass(600f))
        assertEquals(AppWindowWidthClass.Medium, appWindowWidthClass(839.9f))
        assertEquals(AppWindowWidthClass.Expanded, appWindowWidthClass(840f))
        assertEquals(AppWindowWidthClass.Expanded, appWindowWidthClass(1199.9f))
        assertEquals(AppWindowWidthClass.Large, appWindowWidthClass(1200f))
        assertEquals(AppWindowWidthClass.Large, appWindowWidthClass(1599.9f))
        assertEquals(AppWindowWidthClass.ExtraLarge, appWindowWidthClass(1600f))
        assertEquals(AppWindowWidthClass.ExtraLarge, appWindowWidthClass(2560f))
    }

    @Test
    fun `高度按官方三档断点分档`() {
        assertEquals(AppWindowHeightClass.Compact, appWindowHeightClass(0f))
        assertEquals(AppWindowHeightClass.Compact, appWindowHeightClass(479.9f))
        assertEquals(AppWindowHeightClass.Medium, appWindowHeightClass(480f))
        assertEquals(AppWindowHeightClass.Medium, appWindowHeightClass(899.9f))
        assertEquals(AppWindowHeightClass.Expanded, appWindowHeightClass(900f))
        assertEquals(AppWindowHeightClass.Expanded, appWindowHeightClass(1600f))
    }

    @Test
    fun `内容最大行宽仅窄宽窗不设限`() {
        assertEquals(Dp.Unspecified, AppWindowWidthClass.Compact.contentMaxWidth)
        listOf(
            AppWindowWidthClass.Medium,
            AppWindowWidthClass.Expanded,
            AppWindowWidthClass.Large,
            AppWindowWidthClass.ExtraLarge,
        ).forEach { widthClass ->
            assertEquals(720.dp, widthClass.contentMaxWidth)
        }
    }
}
