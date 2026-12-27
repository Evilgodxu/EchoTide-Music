package com.yichao.evilgodxu.feature.home

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.core.data.library.MusicScanner
import com.yichao.evilgodxu.core.data.library.PlaylistRefresher
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.repository.SettingsRepository
import com.yichao.evilgodxu.core.permission.PermissionMonitor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 首页平台能力出口：权限查询与曲库扫描恢复都经环境执行，ViewModel 不持 Context */
internal interface HomeEnvironment {
    fun isMediaAudioGranted(): Boolean

    suspend fun restoreSavedState(state: MusicPlaybackState)

    suspend fun librarySignature(): String?

    suspend fun refreshPlaylist(state: MusicPlaybackState, playlistRefresher: PlaylistRefresher, scannedSignature: String?)

    suspend fun warmUpArtwork(state: MusicPlaybackState)

    suspend fun enrichMetadata(state: MusicPlaybackState, metadataEnricher: MetadataEnricher)
}

internal class AndroidHomeEnvironment(private val context: Context) : HomeEnvironment {
    private val permissionMonitor = PermissionMonitor(context)

    override fun isMediaAudioGranted(): Boolean = permissionMonitor.isMediaAudioGranted()

    override suspend fun restoreSavedState(state: MusicPlaybackState) {
        state.restoreSavedState(context)
    }

    override suspend fun librarySignature(): String? = MusicScanner.signature(context)

    override suspend fun refreshPlaylist(state: MusicPlaybackState, playlistRefresher: PlaylistRefresher, scannedSignature: String?) {
        playlistRefresher.refresh(
            context = context,
            state = state,
            restoreCurrent = true,
            scannedSignature = scannedSignature,
        )
    }

    override suspend fun warmUpArtwork(state: MusicPlaybackState) {
        state.artworkCache.warmUpArtwork(context)
    }

    override suspend fun enrichMetadata(state: MusicPlaybackState, metadataEnricher: MetadataEnricher) {
        metadataEnricher.enrichAndCleanup(context, state)
    }
}
internal class HomeViewModel(
    private val environment: HomeEnvironment,
    private val playbackState: MusicPlaybackState,
    private val playlistRefresher: PlaylistRefresher,
    private val metadataEnricher: MetadataEnricher,
    private val settingsRepository: SettingsRepository,
    // 扫描范围变化后的重建由应用壳注入，页面不反向依赖应用级容器
    private val onRefreshLibrary: () -> Unit,
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    init {
        refreshPermissions()
        viewModelScope.launch {
            settingsRepository.playbackSettings.collect { settings ->
                _uiState.update { it.copy(playbackSettings = settings) }
            }
        }
    }

    // 只核对音频访问；弹窗回调与回前台都走这里
    fun refreshPermissions() {
        val wasGranted = _uiState.value.blockingPermissionsGranted
        _uiState.update { it.copy(mediaAudioGranted = environment.isMediaAudioGranted()) }
        // 授权由无到有即首启动完成，开始建库
        if (!wasGranted && _uiState.value.blockingPermissionsGranted) {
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
            val state = playbackState
            // 权限已到手、恢复与比对还没走完，先摆出扫描态，避免首帧闪「曲库为空」
            state.isScanning = true
            // 先恢复持久化歌单，避免扫描覆盖缓存
            environment.restoreSavedState(state)
            // 签名只取一次：比对与扫描共用，扫描器另有全表查询
            val signature = environment.librarySignature()
            if (needsLibraryScan(state.readLibrarySignature(), signature, state.libraryTracks.size)) {
                environment.refreshPlaylist(state, playlistRefresher, signature)
                // 封面与歌词并行，先就绪先可见
                launch { environment.warmUpArtwork(state) }
                environment.enrichMetadata(state, metadataEnricher)
            } else {
                // 无需重扫，扫描态由刷新器的收尾负责，这里自行撤下
                state.isScanning = false
            }
        }
    }

    // 以下快捷开关与设置页共用同一份播放设置，先更新界面状态再落盘

    fun setVolumeGain(enabled: Boolean) {
        _uiState.update { it.copy(playbackSettings = it.playbackSettings.copy(volumeGain = enabled)) }
        viewModelScope.launch {
            settingsRepository.updatePlaybackSettings { it.copy(volumeGain = enabled) }
        }
    }

    fun setSwipeToChangeTrack(enabled: Boolean) {
        _uiState.update { it.copy(playbackSettings = it.playbackSettings.copy(swipeToChangeTrack = enabled)) }
        viewModelScope.launch {
            settingsRepository.updatePlaybackSettings { it.copy(swipeToChangeTrack = enabled) }
        }
    }

    fun setUsbExclusiveOutput(enabled: Boolean) {
        _uiState.update { it.copy(playbackSettings = it.playbackSettings.copy(usbExclusiveOutput = enabled)) }
        viewModelScope.launch {
            settingsRepository.setUsbExclusiveOutput(enabled)
        }
    }

    // 扫描范围变化后重建曲库，任务放应用作用域不随页面销毁取消
    fun setScanVideos(enabled: Boolean) {
        _uiState.update { it.copy(playbackSettings = it.playbackSettings.copy(scanVideos = enabled)) }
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
