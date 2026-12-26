package com.yichao.evilgodxu.feature.home.component.player

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val VirtualNavigationBarClearance = 48.dp
private val DefaultBottomClearance = 24.dp
private val VirtualNavigationBarMinFullHeight = 40.dp
private const val ThreeButtonNavigationMode = 0
private const val NavigationModeSettingKey = "navigation_mode"

// 临时导航栏在部分 ROM 作为覆盖层弹出且不更新窗口 inset，三键模式直接固定预留整段高度
internal fun playerBottomClearance(
    hasVirtualNavigationBar: Boolean,
    visibleNavigationBarBottom: Dp,
): Dp = if (hasVirtualNavigationBar) {
    VirtualNavigationBarClearance
} else {
    maxOf(DefaultBottomClearance, visibleNavigationBarBottom)
}

internal fun playerLandscapeBottomClearance(hasVirtualNavigationBar: Boolean): Dp =
    if (hasVirtualNavigationBar) VirtualNavigationBarClearance else 0.dp

internal fun isVirtualNavigationBarEnabled(
    navigationMode: Int?,
    navigationBarFullHeight: Dp,
): Boolean = navigationMode?.let { it == ThreeButtonNavigationMode }
    ?: (navigationBarFullHeight >= VirtualNavigationBarMinFullHeight)

@Composable
internal fun rememberVirtualNavigationBarEnabled(): Boolean {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val readMode: () -> Int? = remember(resolver) {
        { runCatching { Settings.Secure.getString(resolver, NavigationModeSettingKey)?.toIntOrNull() }.getOrNull() }
    }
    var mode by remember { mutableStateOf(readMode()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                mode = readMode()
            }
        }
        try {
            resolver.registerContentObserver(
                Settings.Secure.getUriFor(NavigationModeSettingKey),
                false,
                observer,
            )
        } catch (_: SecurityException) {
        }
        onDispose {
            try {
                resolver.unregisterContentObserver(observer)
            } catch (_: SecurityException) {
            }
        }
    }
    val density = LocalDensity.current
    val fullHeight = with(density) { WindowInsets.navigationBarsIgnoringVisibility.getBottom(density).toDp() }
    return isVirtualNavigationBarEnabled(mode, fullHeight)
}
