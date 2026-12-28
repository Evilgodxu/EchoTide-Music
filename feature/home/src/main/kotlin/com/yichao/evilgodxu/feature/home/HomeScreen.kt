package com.yichao.evilgodxu.feature.home

import com.yichao.evilgodxu.core.data.repository.SettingsRepository
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.data.uiplugin.UiPluginRepository
import com.yichao.evilgodxu.core.data.playlist.PlaylistStore
import com.yichao.evilgodxu.core.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.library.PlaylistRefresher
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.yichao.evilgodxu.core.data.uiplugin.UiPluginBootPhase
import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.ui.LocalIsTopLayer
import com.yichao.evilgodxu.core.ui.rememberExpandedForm
import com.yichao.evilgodxu.core.ui.rememberWindowLandscape
import com.yichao.evilgodxu.core.ui.theme.LocalIsDarkTheme
import com.yichao.evilgodxu.core.ui.theme.SystemBarAppearance
import com.yichao.evilgodxu.feature.home.compact.CompactAssembly
import com.yichao.evilgodxu.feature.home.component.panel.HomePage
import com.yichao.evilgodxu.feature.home.component.panel.HomePanelState
import com.yichao.evilgodxu.feature.home.component.panel.rememberHomePanelState
import com.yichao.evilgodxu.feature.home.component.permission.StartupPermissionChain
import com.yichao.evilgodxu.feature.home.component.search.SearchPageViewModel
import com.yichao.evilgodxu.feature.home.component.search.homeSearchPageViewModel
import com.yichao.evilgodxu.feature.home.expanded.ExpandedAssembly
import com.yichao.evilgodxu.feature.home.plugin.PluginHomeHost

// 页面入口：依赖连接与副作用，布局交给组装器
@Composable
fun HomeScreen(
    playbackState: MusicPlaybackState,
    playlistStore: PlaylistStore,
    artistOrderStore: ArtistOrderStore,
    albumOrderStore: AlbumOrderStore,
    favoriteOrderStore: FavoriteOrderStore,
    proxySourceStore: ProxySourceStore,
    metadataEnricher: MetadataEnricher,
    playlistRefresher: PlaylistRefresher,
    uiPluginRepository: UiPluginRepository,
    settingsRepository: SettingsRepository,
    onOpenSettings: () -> Unit,
    // 高级菜单「查看频谱」：跳转频谱页
    onOpenSpectrum: (Long) -> Unit,
    // 高级菜单「编辑元数据」：跳转元数据页
    onOpenMetadata: (Long) -> Unit,
    // 扫描范围变化后重建曲库：应用级任务由宿主注入
    onRefreshLibrary: () -> Unit,
) {
    CompositionLocalProvider(
            LocalHomeDependencies provides HomeDependencies(
                playbackState, playlistStore, artistOrderStore, albumOrderStore,
                favoriteOrderStore, proxySourceStore, metadataEnricher, playlistRefresher, settingsRepository,
            )
        ) {

        // 被覆盖层压住时让出返回键与系统栏写入
        val isTopLayer = LocalIsTopLayer.current
        val appContext = LocalContext.current.applicationContext
        val viewModel: HomeViewModel = viewModel(
            factory = viewModelFactory {
                initializer {
                    HomeViewModel(
                        environment = AndroidHomeEnvironment(appContext),
                        playbackState = playbackState,
                        playlistRefresher = playlistRefresher,
                        metadataEnricher = metadataEnricher,
                        settingsRepository = settingsRepository,
                        onRefreshLibrary = onRefreshLibrary,
                    )
                }
            },
        )
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()

        StartupPermissionChain(
            mediaAudioGranted = uiState.mediaAudioGranted,
            onAudioGranted = viewModel::refreshPermissions,
            markRequested = viewModel::markPermissionRequested,
        )
        // 回前台复检授权，系统设置页授权没有弹窗回调
        LifecycleResumeEffect(Unit) {
            viewModel.refreshPermissions()
            onPauseOrDispose { }
        }

        val loadedPlugin by uiPluginRepository.loadedPlugin.collectAsStateWithLifecycle()
        val activePluginId by uiPluginRepository.activeId.collectAsStateWithLifecycle()
        val bootPhase by uiPluginRepository.bootPhase.collectAsStateWithLifecycle()
        val activePlugin = loadedPlugin?.takeIf {
            activePluginId.isNotBlank() && it.plugin.id == activePluginId
        }

        if (activePlugin != null) {
            // 第三方界面分支：权限链、HomeViewModel 建库与播放服务在外层共用，不挂官方可见 UI
            PluginHomeHost(
                loaded = activePlugin,
                uiPluginRepository = uiPluginRepository,
                onOpenSettings = onOpenSettings,
                onOpenSpectrum = onOpenSpectrum,
                onOpenMetadata = onOpenMetadata,
                onRefreshLibrary = onRefreshLibrary,
            )
        } else if (bootPhase != UiPluginBootPhase.OFFICIAL) {
            // 插件尚未校验/加载完成：只铺启动纸色，绝不先组合官方原生首页再切到插件（冷启动闪原生 UI）
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(uiPluginRepository.bootPaperColor)),
            )
        } else {
            val expandedForm = rememberExpandedForm()
            // 共享状态：旋转不重建 Activity，需跨形态保持
            val panelState = rememberHomePanelState()
            val onToggleLandscape = landscapeToggleAction()
            val onLandscapeModeChange = landscapeModeSwitchAction()

            // 宽屏只留播放页，切入时复位分页与其他页状态
            LaunchedEffect(expandedForm) {
                if (expandedForm) panelState.resetToPlayer()
            }

            HomeSystemBarsEffect(panelState, isTopLayer)
            // 搜索页的返回分流、离开清理与回播放器请求
            val searchPageViewModel = homeSearchPageViewModel()
            HomeBackHandlers(panelState, searchPageViewModel, enabled = isTopLayer && !expandedForm)
            SearchPageSyncEffects(panelState, searchPageViewModel)

            if (expandedForm) {
                ExpandedAssembly(
                    uiState = uiState,
                    panelState = panelState,
                    onOpenSettings = onOpenSettings,
                    onOpenSpectrum = onOpenSpectrum,
                    onOpenMetadata = onOpenMetadata,
                    onToggleLandscape = onToggleLandscape,
                    onLandscapeModeChange = onLandscapeModeChange,
                    onUsbExclusiveChange = viewModel::setUsbExclusiveOutput,
                    onScanVideosChange = viewModel::setScanVideos,
                    onVolumeGainChange = viewModel::setVolumeGain,
                    onSwipeToChangeTrackChange = viewModel::setSwipeToChangeTrack,
                )
            } else {
                CompactAssembly(
                    uiState = uiState,
                    panelState = panelState,
                    onOpenSettings = onOpenSettings,
                    onOpenSpectrum = onOpenSpectrum,
                    onOpenMetadata = onOpenMetadata,
                    onLandscapeModeChange = onLandscapeModeChange,
                    onUsbExclusiveChange = viewModel::setUsbExclusiveOutput,
                    onScanVideosChange = viewModel::setScanVideos,
                    onVolumeGainChange = viewModel::setVolumeGain,
                    onSwipeToChangeTrackChange = viewModel::setSwipeToChangeTrack,
                )
            }
        }

    }
}

// 横竖屏切换：朝向按窗口宽高比，配置可能不刷新
@Composable
private fun landscapeToggleAction(): () -> Unit {
    val activity = LocalActivityResultRegistryOwner.current as? Activity
    val isPortrait = !rememberWindowLandscape()
    return {
        activity?.requestedOrientation = if (isPortrait) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}

// 横屏模式开关：开启进入横屏，关闭恢复未指定朝向（与横屏顶栏关闭横屏的口径一致）
@Composable
private fun landscapeModeSwitchAction(): (Boolean) -> Unit {
    val activity = LocalActivityResultRegistryOwner.current as? Activity
    return { enabled ->
        activity?.requestedOrientation = if (enabled) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}

// 首页背景恒深色，状态栏图标固定白色。
// 底部弹层展开时导航栏落在浅色面板，改按主题取色。
@Composable
private fun HomeSystemBarsEffect(panelState: HomePanelState, isTopLayer: Boolean) {
    val sheetOnTop = panelState.playlistVisible ||
        panelState.audioInfoVisible ||
        panelState.libraryAnalysis.visible
    val lightNavigationBars = sheetOnTop && !LocalIsDarkTheme.current
    SideEffect {
        // 被覆盖层压住时不写入，否则会覆盖上层外观
        if (!isTopLayer) return@SideEffect
        SystemBarAppearance.isLightStatusBars = false
        SystemBarAppearance.isLightNavigationBars = lightNavigationBars
    }
}

// 两级返回：搜索页先清内容，歌单页直接回；覆盖层压住时让出
@Composable
private fun HomeBackHandlers(
    panelState: HomePanelState,
    searchPageViewModel: SearchPageViewModel,
    enabled: Boolean,
) {
    BackHandler(enabled = enabled && panelState.currentPage == HomePage.SEARCH) {
        // 有搜索内容先清空并留在搜索页，没有内容再关闭面板回播放器
        if (!searchPageViewModel.onBack()) panelState.closePanels()
    }
    BackHandler(enabled = enabled && panelState.currentPage == HomePage.PLAYLIST) {
        panelState.closePanels()
    }
}

// 离开搜索页清空结果与错误；起播成功才回播放器
@Composable
private fun SearchPageSyncEffects(
    panelState: HomePanelState,
    searchPageViewModel: SearchPageViewModel,
) {
    val pagerState = panelState.pagerState
    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage != HomePage.SEARCH.ordinal) searchPageViewModel.onPageLeft()
    }
    // 由起播请求驱动而非 isPlaying：已在播放时切歌不产生状态变化，回页会丢失
    val uiState by searchPageViewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(uiState.returnToPlayerRequested) {
        if (!uiState.returnToPlayerRequested) return@LaunchedEffect
        searchPageViewModel.onReturnToPlayerRequested()
        if (panelState.currentPage == HomePage.SEARCH) panelState.closePanels()
    }
}
