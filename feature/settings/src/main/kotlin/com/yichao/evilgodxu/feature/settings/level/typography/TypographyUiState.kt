package com.yichao.evilgodxu.feature.settings.level.typography

import com.yichao.evilgodxu.core.data.settings.LandscapeLyricLayoutParams
import com.yichao.evilgodxu.core.data.settings.LyricContentMode
import com.yichao.evilgodxu.core.data.settings.LyricLayoutDefaults
import com.yichao.evilgodxu.core.data.settings.LyricLayoutParams

// 竖屏、横屏两场景各自调节，显示内容两场景共用
internal data class TypographyUiState(
    val homePortrait: LyricLayoutParams = LyricLayoutDefaults.HOME_PORTRAIT_LAYOUT,
    val homeLandscape: LandscapeLyricLayoutParams = LyricLayoutDefaults.LANDSCAPE_LAYOUT,
    val contentMode: LyricContentMode = LyricLayoutDefaults.CONTENT_MODE,
)
