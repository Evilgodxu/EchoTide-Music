package com.yichao.evilgodxu.core.ui.theme


/** 页面声明的系统栏隐藏请求；横屏全隐藏由 Activity 另行合并 */
enum class SystemBarHideMode { NONE, STATUS_BAR, ALL }

enum class SystemBarTarget { HIDE_ALL, HIDE_STATUS_BAR, VISIBLE }

fun systemBarTargetFor(isLandscape: Boolean, hideMode: SystemBarHideMode): SystemBarTarget =
    when {
        isLandscape || hideMode == SystemBarHideMode.ALL -> SystemBarTarget.HIDE_ALL
        hideMode == SystemBarHideMode.STATUS_BAR -> SystemBarTarget.HIDE_STATUS_BAR
        else -> SystemBarTarget.VISIBLE
    }

/** 首页竖屏全沉浸；覆盖页只隐状态栏、保留导航栏，避免内容避让底部留出空带 */
fun requestedSystemBarHideMode(isHomeOnTop: Boolean, isPortrait: Boolean): SystemBarHideMode =
    when {
        !isPortrait -> SystemBarHideMode.NONE
        isHomeOnTop -> SystemBarHideMode.ALL
        else -> SystemBarHideMode.STATUS_BAR
    }
