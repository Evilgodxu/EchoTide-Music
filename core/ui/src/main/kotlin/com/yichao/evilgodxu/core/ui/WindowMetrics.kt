package com.yichao.evilgodxu.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// 断点对齐官方自适应尺寸类：宽度 5 档、高度 3 档；命名加 App 前缀避免与官方 WindowSizeClass 混淆
enum class AppWindowWidthClass {
    // <600dp
    Compact,
    // 600–840dp
    Medium,
    // 840–1200dp
    Expanded,
    // 1200–1600dp
    Large,
    // ≥1600dp
    ExtraLarge,
}

enum class AppWindowHeightClass {
    // <480dp
    Compact,
    // 480–900dp
    Medium,
    // ≥900dp
    Expanded,
}

data class AppWindowMetrics(
    val widthClass: AppWindowWidthClass,
    val heightClass: AppWindowHeightClass,
    val isLandscape: Boolean,
)

internal fun appWindowWidthClass(widthDp: Float): AppWindowWidthClass = when {
    widthDp >= 1600f -> AppWindowWidthClass.ExtraLarge
    widthDp >= 1200f -> AppWindowWidthClass.Large
    widthDp >= 840f -> AppWindowWidthClass.Expanded
    widthDp >= 600f -> AppWindowWidthClass.Medium
    else -> AppWindowWidthClass.Compact
}

internal fun appWindowHeightClass(heightDp: Float): AppWindowHeightClass = when {
    heightDp >= 900f -> AppWindowHeightClass.Expanded
    heightDp >= 480f -> AppWindowHeightClass.Medium
    else -> AppWindowHeightClass.Compact
}

// 行宽上限：非窄宽窗 720dp，窄宽窗不设限
val AppWindowWidthClass.contentMaxWidth: Dp
    get() = if (this == AppWindowWidthClass.Compact) Dp.Unspecified else 720.dp

// 尺寸类与朝向均由窗口实测宽高推导，不读 Configuration（分屏与自由窗口下配置可能滞后）
@Composable
fun rememberAppWindowMetrics(): AppWindowMetrics {
    val size = LocalWindowInfo.current.containerDpSize
    return AppWindowMetrics(
        widthClass = appWindowWidthClass(size.width.value),
        heightClass = appWindowHeightClass(size.height.value),
        isLandscape = size.width > size.height,
    )
}

// 仅关心横竖比的下层局部布局（如底部弹层高度档位）使用
@Composable
fun rememberWindowLandscape(): Boolean {
    val size = LocalWindowInfo.current.containerDpSize
    return size.width > size.height
}
