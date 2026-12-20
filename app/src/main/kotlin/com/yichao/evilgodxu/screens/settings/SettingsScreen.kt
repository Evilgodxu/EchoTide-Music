package com.yichao.evilgodxu.screens.settings

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.LocalApplication
import com.yichao.evilgodxu.LocalProxySourceStore
import com.yichao.evilgodxu.LocalReplayGainBatch
import com.yichao.evilgodxu.LocalSettingsRepository
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.permission.notificationListenerSettingsIntent
import com.yichao.evilgodxu.screens.settings.assembly.SettingsAssembly
import com.yichao.evilgodxu.screens.settings.component.dialog.GainBatchDialog
import com.yichao.evilgodxu.screens.settings.component.dialog.ThemeSelectionDialog
import com.yichao.evilgodxu.theme.LocalThemeTransitionController
import com.yichao.evilgodxu.theme.StatusBarStyleEffect
import com.yichao.evilgodxu.windowsize.rememberWindowSizeClass
import com.yichao.evilgodxu.update.LocalUpdateViewModel

// 页面入口：分发与副作用，不承载布局
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val application = LocalApplication.current
    val settingsRepository = LocalSettingsRepository.current
    val proxySourceStore = LocalProxySourceStore.current
    val replayGainBatch = LocalReplayGainBatch.current
    val viewModel: SettingsViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                SettingsViewModel(
                    settingsRepository = settingsRepository,
                    environment = AndroidSettingsEnvironment(application, proxySourceStore, replayGainBatch),
                )
            }
        },
    )
    val updateViewModel = LocalUpdateViewModel.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val revealThemeAt: (Offset) -> Unit = LocalThemeTransitionController.current::revealAt
    val context = LocalContext.current

    // 用 Launcher 打开悬浮窗设置，重建后仍能对账
    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.onOverlaySettingsReturned()
    }

    // 通知使用权授权页返回对账
    val notificationListenerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.onNotificationListenerSettingsReturned()
    }

    // 需授权时跳系统通知使用权设置
    LaunchedEffect(uiState.notificationListenerPermissionPending) {
        if (uiState.notificationListenerPermissionPending) {
            runCatching { notificationListenerLauncher.launch(notificationListenerSettingsIntent()) }
                .onFailure { viewModel.onNotificationListenerSettingsReturned() }
        }
    }

    // 授权后自动回前台时不会带回启动结果，需在重新回到前台时再对账一次
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var leftWhilePending = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    if (viewModel.uiState.value.notificationListenerPermissionPending) {
                        leftWhilePending = true
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (leftWhilePending) {
                        leftWhilePending = false
                        viewModel.onNotificationListenerSettingsReturned()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 未授权直接返回时提示一次
    LaunchedEffect(uiState.syncPermissionDeniedNotice) {
        if (uiState.syncPermissionDeniedNotice) {
            Toast.makeText(context, R.string.sync_playback_permission_denied, Toast.LENGTH_SHORT).show()
            viewModel.consumeSyncPermissionDeniedNotice()
        }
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
        onSyncPlaybackEnabledChange = viewModel::setSyncPlaybackEnabled,
        onWordByWordRenderingChange = viewModel::setWordByWordRendering,
        onSwipeToChangeTrackChange = viewModel::setSwipeToChangeTrack,
        onScanVideosChange = viewModel::setScanVideos,
        onBackgroundFlowChange = viewModel::setBackgroundFlow,
        onUsbExclusiveOutputChange = viewModel::setUsbExclusiveOutput,
        onVolumeGainChange = viewModel::setVolumeGain,
        onGainBatchClick = viewModel::openGainBatch,
        onVersionClick = { updateViewModel.checkForUpdate(force = true) },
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
            onDismiss = viewModel::dismissGainBatch,
        )
    }

    if (showThemeDialog) {
        ThemeSelectionDialog(
            currentTheme = uiState.themeMode,
            onDismiss = { showThemeDialog = false },
            onThemeSelected = { mode ->
                // 先播放揭示动画再落库主题
                revealThemeAt(pendingThemeClickPosition)
                viewModel.setThemeMode(mode)
                showThemeDialog = false
            },
        )
    }
}
