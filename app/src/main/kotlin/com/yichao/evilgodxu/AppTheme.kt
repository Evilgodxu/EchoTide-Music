package com.yichao.evilgodxu

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import com.yichao.evilgodxu.core.data.settings.ThemeMode
import com.yichao.evilgodxu.core.ui.ScreenRevealController
import com.yichao.evilgodxu.core.ui.ScreenRevealHost
import com.yichao.evilgodxu.core.ui.theme.EchoTideTheme

// 主题切换整屏揭示入口；圆心为点击位置。揭示动效属于应用导航层，配色本身在 :core:ui
val LocalThemeTransitionController = staticCompositionLocalOf<ScreenRevealController> {
    error("ThemeTransitionController is not provided")
}

// 应用主题：把主题模式接到配色，并挂上整屏揭示宿主
@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val appUiState = LocalAppUiState.current

    val isDarkTheme = when (appUiState.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        else -> darkTheme
    }

    // 整屏揭示：点击瞬间交出新旧主题对照点
    val revealController = remember { ScreenRevealController() }

    CompositionLocalProvider(LocalThemeTransitionController provides revealController) {
        EchoTideTheme(darkTheme = isDarkTheme) {
            ScreenRevealHost(controller = revealController) {
                content()
            }
        }
    }
}
