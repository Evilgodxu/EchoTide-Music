package com.yichao.evilgodxu

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.core.ui.theme.DarkColorScheme
import com.yichao.evilgodxu.core.ui.theme.LightColorScheme
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeColorContrastTest {

    @Test
    fun `浅色主题核心文字容器与主色对比度达标且保持中性灰`() {
        assertCorePalette(LightColorScheme)
    }

    @Test
    fun `深色主题核心文字容器与主色对比度达标且保持中性灰`() {
        assertCorePalette(DarkColorScheme)
    }

    private fun assertCorePalette(scheme: ColorScheme) {
        assertContrastAtLeast(scheme.onBackground, scheme.background, 7.0)
        assertContrastAtLeast(scheme.onSurface, scheme.surface, 7.0)
        assertContrastAtLeast(scheme.onSurfaceVariant, scheme.surface, 4.5)
        assertContrastAtLeast(scheme.onSurfaceVariant, scheme.surfaceContainerHigh, 4.5)
        assertContrastAtLeast(scheme.onPrimary, scheme.primary, 4.5)
        assertContrastAtLeast(scheme.onPrimaryContainer, scheme.primaryContainer, 4.5)
        assertContrastAtLeast(scheme.onSecondary, scheme.secondary, 4.5)
        assertContrastAtLeast(scheme.onSecondaryContainer, scheme.secondaryContainer, 4.5)
        assertContrastAtLeast(scheme.onTertiary, scheme.tertiary, 4.5)
        assertContrastAtLeast(scheme.onTertiaryContainer, scheme.tertiaryContainer, 4.5)
        val dialogButtonBg = composite(scheme.onSurface, AppAlpha.DialogButtonSurface, scheme.surface)
        assertContrastAtLeast(scheme.onSurfaceVariant, dialogButtonBg, 4.5)
        assertTrue("主色应去蓝紫彩度", chroma(scheme.primary) <= 0.04)
        assertTrue("背景应去蓝紫彩度", chroma(scheme.background) <= 0.04)
        assertTrue("面板容器色应去蓝紫彩度", chroma(scheme.surfaceContainerHigh) <= 0.04)
    }

    private fun assertContrastAtLeast(foreground: Color, background: Color, minimum: Double) {
        val ratio = contrastRatio(foreground, background)
        assertTrue("对比度 $ratio 低于 $minimum", ratio >= minimum)
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        val lighter = maxOf(la, lb)
        val darker = minOf(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun luminance(color: Color): Double {
        fun linear(channel: Float): Double {
            val value = channel.toDouble()
            return if (value <= 0.04045) value / 12.92 else Math.pow((value + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)
    }

    private fun chroma(color: Color): Float =
        maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue)

    private fun composite(foreground: Color, alpha: Float, background: Color): Color = Color(
        red = foreground.red * alpha + background.red * (1f - alpha),
        green = foreground.green * alpha + background.green * (1f - alpha),
        blue = foreground.blue * alpha + background.blue * (1f - alpha),
        alpha = 1f,
    )
}