package com.yichao.evilgodxu.navigation

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.yichao.evilgodxu.LocalThemeTransitionController
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.di.AppContainer
import com.yichao.evilgodxu.core.ui.LocalIsTopLayer
import com.yichao.evilgodxu.core.ui.LocalScreenActive
import com.yichao.evilgodxu.core.ui.PAGE_DISSOLVE_MS
import com.yichao.evilgodxu.core.ui.pageDissolveTransform
import com.yichao.evilgodxu.core.ui.rememberWindowLandscape
import com.yichao.evilgodxu.core.ui.theme.AppMotion
import com.yichao.evilgodxu.core.ui.theme.SystemBarAppearance
import com.yichao.evilgodxu.core.ui.theme.SystemBarHideMode
import com.yichao.evilgodxu.core.ui.theme.requestedSystemBarHideMode
import com.yichao.evilgodxu.feature.home.HomeScreen
import com.yichao.evilgodxu.feature.metadata.MetadataScreen
import com.yichao.evilgodxu.feature.settings.SettingsScreen
import com.yichao.evilgodxu.feature.spectrum.SpectrumScreen
import com.yichao.evilgodxu.update.LocalUpdateViewModel
import kotlinx.coroutines.delay

/** 应用根容器：播放页常驻底层，设置页整宽滑入滑出，其余覆盖层原地叠化进出 */
@Composable
fun AppRoot(
    container: AppContainer,
    modifier: Modifier = Modifier,
    onExit: () -> Unit,
) {
    // 同一时刻只有一个覆盖层
    var overlay by rememberSaveable { mutableStateOf<AppDestination?>(null) }
    // 最近在场的覆盖层：决定退场收尾等待时长
    var lastOverlay by remember { mutableStateOf<AppDestination?>(null) }
    SideEffect { if (overlay != null) lastOverlay = overlay }
    val context = LocalContext.current
    val playbackState = container.playbackState
    val isHomeOnTop = overlay == null
    val isPortrait = !rememberWindowLandscape()
    // 首帧直接落位，不延后
    var systemBarsSettled by remember { mutableStateOf(false) }
    LaunchedEffect(isHomeOnTop, isPortrait) {
        val hideMode = requestedSystemBarHideMode(isHomeOnTop, isPortrait)
        if (!systemBarsSettled) {
            SystemBarAppearance.hideMode = hideMode
            systemBarsSettled = true
            return@LaunchedEffect
        }
        // 回播放页恢复全沉浸延后到转场结束；覆盖层仅隐状态栏则立即生效，避免状态栏闪现
        if (hideMode == SystemBarHideMode.ALL && SystemBarAppearance.hideMode != SystemBarHideMode.ALL) {
            delay(overlayExitDuration(lastOverlay).toLong())
        }
        SystemBarAppearance.hideMode = hideMode
    }
    // Context 已本地化，Activity 从注册表所有者取
    val activity = LocalActivityResultRegistryOwner.current as? Activity
    // 预取文案，避免回调读过期资源
    val goHomeHint = stringResource(R.string.back_again_go_home)
    val exitHint = stringResource(R.string.back_again_exit)

    // 本回调最早注册故优先级最低；页面未处理才轮到这里
    var lastHomeBackTime by remember { mutableLongStateOf(0L) }
    BackHandler {
        if (overlay != null) {
            overlay = null
            return@BackHandler
        }
        val now = System.currentTimeMillis()
        if (now - lastHomeBackTime < DOUBLE_BACK_EXIT_MS) {
            if (playbackState.isPlayerActive) {
                // 播放中则退到桌面，保留后台播放
                activity?.moveTaskToBack(true)
            } else {
                playbackState.releaseIfIdle()
                onExit()
            }
        } else {
            lastHomeBackTime = now
            val hint =
                if (playbackState.isPlayerActive) goHomeHint else exitHint
            Toast.makeText(context, hint, Toast.LENGTH_SHORT).show()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        CompositionLocalProvider(
            LocalIsTopLayer provides (overlay == null),
            // 覆盖层压住即停摆：首页的背景帧循环与转场不再消耗 vsync 与工作线程
            LocalScreenActive provides (overlay == null),
        ) {
            HomeHost(
                container = container,
                onOpenSettings = { overlay = Settings },
                onOpenSpectrum = { trackId -> overlay = Spectrum(trackId) },
                onOpenMetadata = { trackId -> overlay = Metadata(trackId) },
            )
        }
        AnimatedContent(
            targetState = overlay,
            modifier = Modifier.fillMaxSize(),
            // 设置页与首页左滑进入、页内层级同为整宽横移，其余覆盖层与切歌同款原地叠化
            transitionSpec = {
                val slideSpec = tween<IntOffset>(AppMotion.Standard)
                when {
                    targetState is Settings -> slideInHorizontally(slideSpec) { it } togetherWith
                        ExitTransition.None

                    initialState is Settings -> EnterTransition.None togetherWith
                        slideOutHorizontally(slideSpec) { it }

                    else -> pageDissolveTransform()
                }
            },
            label = "overlay_page",
        ) { destination ->
            if (destination != null) {
                OverlayPage(destination = destination, onBack = { overlay = null }, container = container)
            } else {
                // 留空，底层播放页自显
                Box(Modifier.fillMaxSize())
            }
        }
    }
}

// 每次打开一份独立 ViewModelStore，关闭即清空
@Composable
private fun OverlayPage(
    destination: AppDestination,
    onBack: () -> Unit,
    container: AppContainer,
) {
    val owner = remember(destination) { OverlayViewModelStoreOwner() }
    val playbackState = container.playbackState
    DisposableEffect(owner) {
        onDispose { owner.viewModelStore.clear() }
    }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
        when (destination) {
            is Home -> Unit
            is Settings -> SettingsHost(container = container, onBack = onBack)
            is Spectrum -> SpectrumScreen(
                trackId = destination.trackId,
                playbackState = playbackState,
                onBack = onBack,
            )
            is Metadata -> MetadataHost(container = container, trackId = destination.trackId, onBack = onBack)
        }
    }
}

// 播放页的应用侧接线：曲库重建走应用级容器
@Composable
private fun HomeHost(
    container: AppContainer,
    onOpenSettings: () -> Unit,
    onOpenSpectrum: (Long) -> Unit,
    onOpenMetadata: (Long) -> Unit,
) {
    HomeScreen(
        playbackState = container.playbackState,
        playlistStore = container.playlistStore,
        artistOrderStore = container.artistOrderStore,
        albumOrderStore = container.albumOrderStore,
        favoriteOrderStore = container.favoriteOrderStore,
        proxySourceStore = container.proxySourceStore,
        metadataEnricher = container.metadataEnricher,
        playlistRefresher = container.playlistRefresher,
        uiPluginRepository = container.uiPluginRepository,
        settingsRepository = container.settingsRepository,
        onOpenSettings = onOpenSettings,
        onOpenSpectrum = onOpenSpectrum,
        onOpenMetadata = onOpenMetadata,
        onRefreshLibrary = container::refreshLibrary,
    )
}

@Composable
private fun MetadataHost(container: AppContainer, trackId: Long, onBack: () -> Unit) {
    MetadataScreen(
        proxySourceStore = container.proxySourceStore,
        playbackState = container.playbackState,
        trackId = trackId,
        onBack = onBack,
    )
}

@Composable
private fun SettingsHost(container: AppContainer, onBack: () -> Unit) {
    val updateViewModel = LocalUpdateViewModel.current
    val revealTheme = LocalThemeTransitionController.current
    SettingsScreen(
        settingsRepository = container.settingsRepository,
        proxySourceStore = container.proxySourceStore,
        uiPluginRepository = container.uiPluginRepository,
        replayGainBatch = container.replayGainBatch,
        onRevealThemeAt = revealTheme::revealAt,
        onCheckForUpdate = { updateViewModel.checkForUpdate(force = true) },
        onRefreshLibrary = container::refreshLibrary,
        onBack = onBack,
    )
}

private class OverlayViewModelStoreOwner : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

// 播放页双击返回间隔
private const val DOUBLE_BACK_EXIT_MS = 2000L

// 覆盖层退场时长：设置页整宽横移，其余叠化
private fun overlayExitDuration(destination: AppDestination?): Int =
    if (destination is Settings) AppMotion.Standard else PAGE_DISSOLVE_MS
