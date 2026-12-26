package com.yichao.evilgodxu.feature.home.component.timer

import androidx.compose.runtime.Immutable

/** 首页定时关闭的界面快照：配置对话框与倒计时状态 */
@Immutable
internal data class HomeTimerUiState(
    // 配置对话框里正在调整的分钟数
    val minutes: Int = 0,
    // 倒计时剩余分钟，0 表示未在计时
    val remainingMinutes: Int = 0,
    // 配置对话框是否展开
    val dialogVisible: Boolean = false,
)
