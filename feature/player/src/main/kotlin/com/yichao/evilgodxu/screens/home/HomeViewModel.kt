package com.yichao.evilgodxu.screens.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.music.library.MusicScanner
import com.yichao.evilgodxu.data.music.library.PlaylistRefresher
import com.yichao.evilgodxu.data.music.metadata.MetadataEnricher
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.repository.SettingsRepository
import com.yichao.evilgodxu.permission.PermissionMonitor
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class HomeViewModel(
    application: Application,
    private val playbackState: MusicPlaybackState,
    private val playlistRefresher: PlaylistRefresher,
    private val metadataEnricher: MetadataEnricher,
    private val settingsRepository: SettingsRepository,
    // 扫描范围变化后的重建由应用壳注入，页面不反向依赖应用级容器
    private val onRefreshLibrary: () -> Unit,
) : AndroidViewModel(application) {

    private val permissionMonitor = PermissionMonitor(getApplication())

    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    init {
        refreshPermissions()
        viewModelScope.launch {
            settingsRepository.playbackSettings.collect { settings ->
                _state.update { it.copy(playbackSettings = settings) }
            }
        }
    }

    // 只核对音频访问；弹窗回调与回前台都走这里
    fun refreshPermissions() {
        val wasGranted = _state.value.blockingPermissionsGranted
        _state.update { it.copy(mediaAudioGranted = permissionMonitor.isMediaAudioGranted()) }
        // 授权由无到有即首启动完成，开始建库
        if (!wasGranted && _state.value.blockingPermissionsGranted) {
            loadLibrary()
        }
    }

    // 曲库只加载一次：首启动建库，冷启动按签名补扫
    private var libraryLoadStarted = false

    // 每轮启动各项权限只问一次，拒绝后不再追问
    private val startupPermissionRequests = StartupPermissionRequests()

    /** 登记申请；false 表示本轮已问过，应跳过 */
    fun markPermissionRequested(key: String): Boolean = startupPermissionRequests.markRequested(key)

    private fun loadLibrary() {
        if (libraryLoadStarted) return
        libraryLoadStarted = true
        viewModelScope.launch {
            val context = getApplication<Application>()
            val state = playbackState
            // 权限已到手、恢复与比对还没走完，先摆出扫描态，避免首帧闪「曲库为空」
            state.isScanning = true
            // 先恢复持久化歌单，避免扫描覆盖缓存
            state.restoreSavedState(context)
            // 签名只取一次：比对与扫描共用，扫描器另有全表查询
            val signature = MusicScanner.signature(context)
            if (needsLibraryScan(state.readLibrarySignature(), signature, state.libraryTracks.size)) {
                playlistRefresher.refresh(
                    context = context,
                    state = state,
                    restoreCurrent = true,
                    scannedSignature = signature,
                )
                // 封面与歌词并行，先就绪先可见
                launch { state.artworkCache.warmUpArtwork(context) }
                metadataEnricher.enrichAndCleanup(context, state)
            } else {
                // 无需重扫，扫描态由刷新器的收尾负责，这里自行撤下
                state.isScanning = false
            }
        }
    }

    // 以下快捷开关与设置页共用同一份播放设置，先更新界面状态再落盘
    fun setAutoTransition(enabled: Boolean) {
        _state.update { it.copy(playbackSettings = it.playbackSettings.copy(autoTransition = enabled)) }
        viewModelScope.launch {
            settingsRepository.updatePlaybackSettings { it.copy(autoTransition = enabled) }
        }
    }

    fun setVolumeGain(enabled: Boolean) {
        _state.update { it.copy(playbackSettings = it.playbackSettings.copy(volumeGain = enabled)) }
        viewModelScope.launch {
            settingsRepository.updatePlaybackSettings { it.copy(volumeGain = enabled) }
        }
    }

    fun setUsbExclusiveOutput(enabled: Boolean) {
        _state.update { it.copy(playbackSettings = it.playbackSettings.copy(usbExclusiveOutput = enabled)) }
        viewModelScope.launch {
            settingsRepository.setUsbExclusiveOutput(enabled)
        }
    }

    // 扫描范围变化后重建曲库，任务放应用作用域不随页面销毁取消
    fun setScanVideos(enabled: Boolean) {
        _state.update { it.copy(playbackSettings = it.playbackSettings.copy(scanVideos = enabled)) }
        viewModelScope.launch {
            settingsRepository.updatePlaybackSettings { it.copy(scanVideos = enabled) }
            onRefreshLibrary()
        }
    }

}

/** 本轮启动的权限申请记录：同一权限只问一次 */
internal class StartupPermissionRequests {
    private val requested = mutableSetOf<String>()

    fun markRequested(key: String): Boolean = requested.add(key)
}

/** 是否需要重扫：无缓存、签名变化或取不到签名都重扫；签名相同但曲目更少即补扫，只判少 */
internal fun needsLibraryScan(
    savedSignature: String?,
    currentSignature: String?,
    libraryTrackCount: Int,
): Boolean {
    if (savedSignature == null || currentSignature == null) return true
    if (currentSignature != savedSignature) return true
    // 签名首位是扫描曲目数，坏值按需要重扫处理
    val scannedCount = savedSignature.substringBefore(':').toIntOrNull() ?: return true
    return libraryTrackCount < scannedCount
}
