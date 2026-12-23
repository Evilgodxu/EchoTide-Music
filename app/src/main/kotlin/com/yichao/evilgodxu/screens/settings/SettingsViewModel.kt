package com.yichao.evilgodxu.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.repository.SettingsRepository
import com.yichao.evilgodxu.data.settings.MiniPlayerLayoutConfig
import com.yichao.evilgodxu.data.settings.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 设置页状态：能力经环境注入，可单测 */
class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val environment: SettingsEnvironment,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        SettingsUiState(version = environment.appVersion),
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { it.copy(themeMode = settings.themeMode) }
            }
        }
        viewModelScope.launch {
            settingsRepository.playbackSettings.collect { playback ->
                _uiState.update { it.copy(playback = playback) }
            }
        }
        viewModelScope.launch {
            settingsRepository.miniPlayerLayout.collect { layout ->
                _uiState.update { it.copy(miniPlayerLayout = layout) }
            }
        }
        // 音源列表由存储状态流驱动
        viewModelScope.launch {
            environment.proxySources.collect { sources ->
                _uiState.update { it.copy(proxySources = sources) }
            }
        }
        // 批量增益计算进度由应用级任务驱动
        viewModelScope.launch {
            environment.gainBatch.collect { batch ->
                _uiState.update { it.copy(gainBatch = batch) }
            }
        }
        refreshCacheUsage()
    }

    fun setMiniPlayerEnabled(enabled: Boolean) {
        _uiState.update { it.copy(playback = it.playback.copy(miniPlayerEnabled = enabled)) }
        viewModelScope.launch {
            settingsRepository.updatePlaybackSettings { it.copy(miniPlayerEnabled = enabled) }
            if (enabled && !environment.canDrawOverlays()) {
                // 置待授权状态，返回时统一对账
                _uiState.update { it.copy(overlayPermissionPending = true) }
                environment.startOverlayGrantMonitor()
            } else if (!enabled) {
                // 关闭开关即停止监控
                environment.stopOverlayGrantMonitor()
                _uiState.update { it.copy(overlayPermissionPending = false) }
            }
        }
    }

    // 悬浮窗设置页返回
    fun onOverlaySettingsReturned() {
        _uiState.update { it.copy(overlayPermissionPending = false) }
        if (!environment.canDrawOverlays()) {
            // 未授予则停止监控并回滚开关
            environment.stopOverlayGrantMonitor()
            viewModelScope.launch {
                settingsRepository.updatePlaybackSettings { it.copy(miniPlayerEnabled = false) }
                _uiState.update { it.copy(playback = it.playback.copy(miniPlayerEnabled = false)) }
            }
        }
    }

    fun setMiniPlayerEdgeSnap(enabled: Boolean) {
        _uiState.update {
            it.copy(miniPlayerLayout = it.miniPlayerLayout.copy(edgeSnapEnabled = enabled))
        }
        viewModelScope.launch {
            settingsRepository.updateMiniPlayerLayout { current ->
                current.copy(edgeSnapEnabled = enabled)
            }
        }
    }

    fun setMiniPlayerPositionLocked(locked: Boolean) {
        _uiState.update {
            it.copy(miniPlayerLayout = it.miniPlayerLayout.copy(positionLocked = locked))
        }
        viewModelScope.launch {
            settingsRepository.updateMiniPlayerLayout { current ->
                current.copy(positionLocked = locked)
            }
        }
    }

    fun resetMiniPlayerPosition() {
        viewModelScope.launch {
            settingsRepository.updateMiniPlayerLayout { current ->
                current.copy(
                    xRatio = MiniPlayerLayoutConfig.DEFAULT_X_RATIO,
                    yRatio = MiniPlayerLayoutConfig.DEFAULT_Y_RATIO,
                )
            }
        }
    }

    fun setWordByWordRendering(enabled: Boolean) {
        _uiState.update { it.copy(playback = it.playback.copy(wordByWordRendering = enabled)) }
        viewModelScope.launch {
            settingsRepository.updatePlaybackSettings { it.copy(wordByWordRendering = enabled) }
        }
    }

    fun setSwipeToChangeTrack(enabled: Boolean) {
        _uiState.update { it.copy(playback = it.playback.copy(swipeToChangeTrack = enabled)) }
        viewModelScope.launch {
            settingsRepository.updatePlaybackSettings { it.copy(swipeToChangeTrack = enabled) }
        }
    }

    fun setBackgroundFlow(enabled: Boolean) {
        _uiState.update { it.copy(playback = it.playback.copy(backgroundFlow = enabled)) }
        viewModelScope.launch {
            settingsRepository.updatePlaybackSettings { it.copy(backgroundFlow = enabled) }
        }
    }

    // 只落盘，由播放服务订阅生效
    fun setVolumeGain(enabled: Boolean) {
        _uiState.update { it.copy(playback = it.playback.copy(volumeGain = enabled)) }
        viewModelScope.launch {
            settingsRepository.updatePlaybackSettings { it.copy(volumeGain = enabled) }
        }
    }

    // 扫描范围随开关变化，落盘后重建曲库
    fun setScanVideos(enabled: Boolean) {
        _uiState.update { it.copy(playback = it.playback.copy(scanVideos = enabled)) }
        viewModelScope.launch {
            settingsRepository.updatePlaybackSettings { it.copy(scanVideos = enabled) }
            environment.refreshLibrary()
        }
    }

    // 只落盘，由播放服务订阅生效
    fun setUsbExclusiveOutput(enabled: Boolean) {
        _uiState.update { state ->
            state.copy(playback = state.playback.copy(usbExclusiveOutput = enabled))
        }
        viewModelScope.launch {
            settingsRepository.setUsbExclusiveOutput(enabled)
        }
    }

    // 批量重算曲库增益标签，先确认再开跑
    fun openGainBatch() = environment.openGainBatch()

    fun startGainBatch() = environment.startGainBatch()

    // 确认阶段切换是否跳过已计算曲目
    fun toggleGainBatchSkipComputed() = environment.toggleGainBatchSkipComputed()

    // 处理中只收起对话框，任务继续跑
    fun dismissGainBatch() = environment.dismissGainBatch()

    // 层级只记去向
    fun openPage(page: SettingsPage) {
        _uiState.update { it.copy(page = page) }
    }

    // 只落盘，浮动层由应用根容器按 AppUiState 显示
    fun backToRoot() {
        _uiState.update { it.copy(page = SettingsPage.ROOT) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            settingsRepository.saveThemeMode(mode)
        }
    }

    // 链接先拉取，文本直接解析
    fun importProxySource(content: String) {
        viewModelScope.launch {
            val message = environment.importProxySource(content)
            _uiState.update {
                it.copy(proxyImportMessage = message.text, proxyImportFailed = message.failed)
            }
            // 列表由存储变更监听刷新
        }
    }

    // 停用即停止参与解析
    fun setProxySourceEnabled(name: String, enabled: Boolean) {
        viewModelScope.launch { environment.setProxySourceEnabled(name, enabled) }
    }

    fun removeProxySource(name: String) {
        viewModelScope.launch { environment.removeProxySource(name) }
    }

    fun clearProxyImportMessage() {
        _uiState.update { it.copy(proxyImportMessage = null, proxyImportFailed = false) }
    }

    // 采样缓存合计，明细在缓存页
    private fun refreshCacheUsage() {
        viewModelScope.launch {
            val totalBytes = environment.sampleCacheBytes()
            _uiState.update { it.copy(cacheTotalBytes = totalBytes) }
        }
    }
}
