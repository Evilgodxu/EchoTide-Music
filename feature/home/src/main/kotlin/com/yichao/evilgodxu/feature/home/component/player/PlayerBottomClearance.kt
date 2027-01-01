package com.yichao.evilgodxu.feature.home.component.player

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val DefaultBottomClearance = 24.dp

// 按可见导航栏底部 inset 避让，导航栏隐藏时保留最小留白
internal fun playerBottomClearance(visibleNavigationBarBottom: Dp): Dp =
    maxOf(DefaultBottomClearance, visibleNavigationBarBottom)

internal fun playerLandscapeBottomClearance(visibleNavigationBarBottom: Dp): Dp =
    visibleNavigationBarBottom
