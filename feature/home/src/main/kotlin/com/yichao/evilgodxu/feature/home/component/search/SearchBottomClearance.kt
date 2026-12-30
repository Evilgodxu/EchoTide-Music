package com.yichao.evilgodxu.feature.home.component.search

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.yichao.evilgodxu.feature.home.component.player.playerBottomClearance

private val KeyboardOpenBottomGap = 8.dp
// 播放控制栏点击区 48dp、图标 32dp 居中，图标下沿比容器底边多 8dp，搜索框按图标下沿对齐
private val PlayerControlIconInset = 8.dp

// 与播放页同一套底部净空：键盘收起时对齐播放控制栏图标下沿，键盘弹出时只留 8dp 贴键盘间距
internal fun searchBottomClearance(
    hasVirtualNavigationBar: Boolean,
    visibleNavigationBarBottom: Dp,
    imeBottom: Dp,
): Dp = if (imeBottom > 0.dp) {
    KeyboardOpenBottomGap
} else {
    playerBottomClearance(hasVirtualNavigationBar, visibleNavigationBarBottom) + PlayerControlIconInset
}
