package com.yichao.evilgodxu.core.ui

import androidx.compose.ui.graphics.Color
import com.yichao.evilgodxu.core.model.ArgbColor

// 数据层的 ARGB 值转界面层颜色
public fun ArgbColor.toColor(): Color = Color(argb)
