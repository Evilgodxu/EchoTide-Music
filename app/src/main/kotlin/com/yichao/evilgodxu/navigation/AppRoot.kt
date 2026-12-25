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
import com.yichao.evilgodxu.App
import com.yichao.evilgodxu.LocalApplication
import com.yichao.evilgodxu.LocalMixProfileBatch
import com.yichao.evilgodxu.LocalPlaybackState
import com.yichao.evilgodxu.LocalProxySourceStore
import com.yichao.evilgodxu.LocalReplayGainBatch
import com.yichao.evilgodxu.LocalSettingsRepository
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.screens.home.HomeScreen
import com.yichao.evilgodxu.screens.metadata.MetadataScreen
import com.yichao.evilgodxu.screens.settings.SettingsScreen
import com.yichao.evilgodxu.screens.spectrum.SpectrumScreen
import com.yichao.evilgodxu.screens.spectrum.findSpectrumTrack
import com.yichao.evilgodxu.theme.AppMotion
import com.yichao.evilgodxu.theme.LocalThemeTransitionController
import com.yichao.evilgodxu.theme.SystemBarAppearance
import com.yichao.evilgodxu.theme.SystemBarHideMode
import com.yichao.evilgodxu.theme.requestedSystemBarHideMode
import com.yichao.evilgodxu.ui.component.PAGE_DISSOLVE_MS
import com.yichao.evilgodxu.ui.component.pageDissolveTransform
import com.yichao.evilgodxu.update.LocalUpdateViewModel
import com.yichao.evilgodxu.windowsize.rememberWindowLandscape
import kotlinx.coroutines.delay

/** 应用根容器：播放页常驻底层，设置页整宽滑入滑出，其余覆盖层原地叠化进出 */
@Composable
fun AppRoot(
    modifier: Modifier = Modifier,
    onExit: () -> Unit,
) {
    // 同一时刻只有一个覆盖层
    var overlay by rememberSaveable { mutableStateOf<AppDestination?>(null) }
    // 最近在场的覆盖层：决定退场收尾等待时长
    var lastOverlay by remember { mutableStateOf<AppDestination?>(null) }
    SideEffect { if (overlay != null) lastOverlay = overlay }
    val context = LocalContext.current
    val playbackState = LocalPlaybackState.current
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
                OverlayPage(destination = destination, onBack = { overlay = null })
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
) {
    val owner = remember(destination) { OverlayViewModelStoreOwner() }
    // 频谱页只认目标曲目，曲目定位留在应用侧按当前播放态解析
    val playbackState = LocalPlaybackState.current
    DisposableEffect(owner) {
        onDispose { owner.viewModelStore.clear() }
    }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
        when (destination) {
            is Home -> Unit
            is Settings -> SettingsHost(onBack = onBack)
            is Spectrum -> SpectrumScreen(
                    trackId = destination.trackId,
                    targetTrack = findSpectrumTrack(playbackState, destination.trackId),
                    onBack = onBack,
                )
            is Metadata -> MetadataHost(trackId = destination.trackId, onBack = onBack)
        }
    }
}

// 播放页的应用侧接线：曲库重建走应用级容器
@Composable
private fun HomeHost(
    onOpenSettings: () -> Unit,
    onOpenSpectrum: (Long) -> Unit,
    onOpenMetadata: (Long) -> Unit,
) {
    val application = LocalApplication.current as App
    HomeScreen(
        onOpenSettings = onOpenSettings,
        onOpenSpectrum = onOpenSpectrum,
        onOpenMetadata = onOpenMetadata,
        onRefreshLibrary = application.container::refreshLibrary,
    )
}

// 元数据页的应用侧接线：应用与播放状态在宿主取出后传入
@Composable
private fun MetadataHost(trackId: Long, onBack: () -> Unit) {
    MetadataScreen(
        application = LocalApplication.current,
        playbackState = LocalPlaybackState.current,
        trackId = trackId,
        onBack = onBack,
    )
}

// 设置页的应用侧接线：仓库、应用级任务与宿主能力都在此组装
@Composable
private fun SettingsHost(onBack: () -> Unit) {
    val application = LocalApplication.current as App
    val updateViewModel = LocalUpdateViewModel.current
    val revealTheme = LocalThemeTransitionController.current
    SettingsScreen(
        settingsRepository = LocalSettingsRepository.current,
        proxySourceStore = LocalProxySourceStore.current,
        replayGainBatch = LocalReplayGainBatch.current,
        mixProfileBatch = LocalMixProfileBatch.current,
        onRevealThemeAt = revealTheme::revealAt,
        onCheckForUpdate = { updateViewModel.checkForUpdate(force = true) },
        onRefreshLibrary = application.container::refreshLibrary,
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
