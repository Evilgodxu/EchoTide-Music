package com.yichao.evilgodxu.navigation

import androidx.compose.runtime.compositionLocalOf

// 播放页是否为最上层；被压住时页内返回须让出
val LocalIsTopLayer = compositionLocalOf { true }

// 页面是否活跃：被覆盖层压住期间置为 false，持续动画与帧循环据此停摆
// 与 LocalIsTopLayer 分开，因为「最上层」还承担点击与返回语义，活跃度只描述是否该继续消耗资源
val LocalScreenActive = compositionLocalOf { true }