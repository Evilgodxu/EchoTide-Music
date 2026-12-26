package com.yichao.evilgodxu.feature.settings

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.audio.analysis.MixProfileBatchController
import com.yichao.evilgodxu.core.data.analysis.ReplayGainBatchController
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.data.repository.SettingsRepository
import com.yichao.evilgodxu.core.ui.rememberWindowSizeClass
import com.yichao.evilgodxu.core.ui.theme.StatusBarStyleEffect
import com.yichao.evilgodxu.feature.settings.assembly.SettingsAssembly
import com.yichao.evilgodxu.feature.settings.component.dialog.BatchTaskDialog
import com.yichao.evilgodxu.feature.settings.component.dialog.GainBatchDialog
import com.yichao.evilgodxu.feature.settings.component.dialog.MIX_PROFILE_BATCH_TEXTS
import com.yichao.evilgodxu.feature.settings.component.dialog.ThemeSelectionDialog

// 页面入口：分发与副作用，不承载布局；应用级依赖与能力由宿主接线传入
@Composable
fun SettingsScreen(
    settingsRepository: SettingsRepository,
    proxySourceStore: ProxySourceStore,
    replayGainBatch: ReplayGainBatchController,
    mixProfileBatch: MixProfileBatchController,
    onRevealThemeAt: (Offset) -> Unit,
    onCheckForUpdate: () -> Unit,
    onRefreshLibrary: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val viewModel: SettingsViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                SettingsViewModel(
                    settingsRepository = settingsRepository,
                    environment = AndroidSettingsEnvironment(
                        context = context.applicationContext,
                        proxySourceStore = proxySourceStore,
                        gainBatchController = replayGainBatch,
                        mixProfileBatchController = mixProfileBatch,
                        onRefreshLibrary = onRefreshLibrary,
                    ),
                )
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // 用 Launcher 打开悬浮窗设置，重建后仍能对账
    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.onOverlaySettingsReturned()
    }

    // 需授权时跳系统悬浮窗设置
    LaunchedEffect(uiState.overlayPermissionPending) {
        if (uiState.overlayPermissionPending) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                "package:${context.packageName}".toUri(),
            )
            runCatching { overlayPermissionLauncher.launch(intent) }
                .onFailure { viewModel.onOverlaySettingsReturned() }
        }
    }

    // 状态栏图标跟随主题
    StatusBarStyleEffect()

    // 层级先接管返回，根页才交给导航栈
    BackHandler(enabled = uiState.page != SettingsPage.ROOT) {
        viewModel.backToRoot()
    }

    // 弹层挂在骨架层，组装器只上抛请求
    var showThemeDialog by remember { mutableStateOf(false) }
    var pendingThemeClickPosition by remember { mutableStateOf(Offset.Zero) }

    // 尺寸类在此计算后下传
    SettingsAssembly(
        windowSizeClass = rememberWindowSizeClass(),
        uiState = uiState,
        onBack = onBack,
        onPageBack = viewModel::backToRoot,
        onOpenPage = viewModel::openPage,
        onThemeClick = { position ->
            pendingThemeClickPosition = position
            showThemeDialog = true
        },
        onMiniPlayerEnabledChange = viewModel::setMiniPlayerEnabled,
        onWordByWordRenderingChange = viewModel::setWordByWordRendering,
        onSwipeToChangeTrackChange = viewModel::setSwipeToChangeTrack,
        onAutoTransitionChange = viewModel::setAutoTransition,
        onScanVideosChange = viewModel::setScanVideos,
        onBackgroundFlowChange = viewModel::setBackgroundFlow,
        onUsbExclusiveOutputChange = viewModel::setUsbExclusiveOutput,
        onVolumeGainChange = viewModel::setVolumeGain,
        onGainBatchClick = viewModel::openGainBatch,
        onMixProfileBatchClick = viewModel::openMixProfileBatch,
        onVersionClick = onCheckForUpdate,
        onProxySourceImport = viewModel::importProxySource,
        onProxySourceToggle = viewModel::setProxySourceEnabled,
        onProxySourceRemove = viewModel::removeProxySource,
        onProxyImportMessageDismiss = viewModel::clearProxyImportMessage,
        modifier = modifier,
    )

    // 批量增益计算进度：收起后任务继续，回到本页仍可接着看
    if (uiState.gainBatch.visible) {
        GainBatchDialog(
            state = uiState.gainBatch,
            onStart = viewModel::startGainBatch,
            onToggleSkipComputed = viewModel::toggleGainBatchSkipComputed,
            onDismiss = viewModel::dismissGainBatch,
        )
    }

    // 混音画像预分析进度：收起后任务继续
    if (uiState.mixProfileBatch.visible) {
        BatchTaskDialog(
            state = uiState.mixProfileBatch,
            texts = MIX_PROFILE_BATCH_TEXTS,
            onStart = viewModel::startMixProfileBatch,
            onToggleSkipComputed = viewModel::toggleMixProfileBatchSkipComputed,
            onDismiss = viewModel::dismissMixProfileBatch,
        )
    }

    if (showThemeDialog) {
        ThemeSelectionDialog(
            currentTheme = uiState.themeMode,
            onDismiss = { showThemeDialog = false },
            onThemeSelected = { mode ->
                // 先播放揭示动画再落库主题
                onRevealThemeAt(pendingThemeClickPosition)
                viewModel.setThemeMode(mode)
                showThemeDialog = false
            },
        )
    }
}
