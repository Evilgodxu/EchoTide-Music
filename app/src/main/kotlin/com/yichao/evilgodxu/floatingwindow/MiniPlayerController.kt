package com.yichao.evilgodxu.floatingwindow

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.Settings
import androidx.compose.runtime.staticCompositionLocalOf
import com.yichao.evilgodxu.core.data.library.PlaylistRefresher
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.ExternalPlaybackLoader
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.repository.SettingsRepository
import com.yichao.evilgodxu.core.data.settings.MiniPlayerLayoutConfig
import com.yichao.evilgodxu.core.data.settings.miniPlayerEnabledFlow
import com.yichao.evilgodxu.core.permission.bringAppToFront
import com.yichao.evilgodxu.service.MusicPlaybackService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

val LocalMiniPlayerController = staticCompositionLocalOf<MiniPlayerController?> { null }

// 悬浮播放条随前后台切换显隐
class MiniPlayerController(
    private val context: Context,
    private val playbackState: MusicPlaybackState,
    private val playlistRefresher: PlaylistRefresher,
    private val metadataEnricher: MetadataEnricher,
    private val settingsRepository: SettingsRepository,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    // 退出专用作用域：清理与结束进程须走完
    private val exitScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // 外部音频播放：装载与会话监听在此
    private val externalPlaybackLoader = ExternalPlaybackLoader(
        context = context,
        playbackState = playbackState,
        playlistRefresher = playlistRefresher,
        metadataEnricher = metadataEnricher,
    )
    private var miniPlayerManager: MiniPlayerViewManager? = null
    private var miniPlayerTemporarilyHidden = false
    private var miniPlayerEnabled = true
    private var miniPlayerLayout = MiniPlayerLayoutConfig()
    private var appInForeground = true
    private val prefsJobs = mutableListOf<Job>()

    init {
        // 悬浮播放开关关闭时移除迷你播放器
        prefsJobs += scope.launch {
            context.miniPlayerEnabledFlow().collect { enabled ->
                miniPlayerEnabled = enabled
                if (!enabled) dismissMiniPlayer()
            }
        }
        prefsJobs += scope.launch {
            settingsRepository.miniPlayerLayout.collect { config ->
                miniPlayerLayout = config
                miniPlayerManager?.updateLayoutConfig(config)
            }
        }
        // 定时关闭到点且曲目播毕后结束应用
        playbackState.onSleepTimerFinished = { exitApplication() }
    }

    // 外部音频直接播放：留在应用内，不建悬浮播放条
    fun playExternal(uri: Uri) {
        externalPlaybackLoader.play(uri)
    }

    fun showMiniPlayer() {
        if (miniPlayerManager != null) return
        // 无悬浮窗权限则跳过
        if (!Settings.canDrawOverlays(context)) return
        miniPlayerManager = MiniPlayerViewManager(
            context = context,
            playbackState = playbackState,
            initialLayoutConfig = miniPlayerLayout,
            onOpenApp = { openApp() },
            onSwipedDismiss = {
                miniPlayerTemporarilyHidden = true
                miniPlayerManager = null
            },
            onPositionSettled = { xRatio, yRatio ->
                scope.launch {
                    settingsRepository.updateMiniPlayerLayout { current ->
                        current.copy(xRatio = xRatio, yRatio = yRatio)
                    }
                }
            },
        ).also { it.show() }
    }

    fun dismissMiniPlayer() {
        miniPlayerManager?.dismiss()
        miniPlayerManager = null
    }

    // 点封面回应用；详情操作在应用内
    private fun openApp() = bringAppToFront(context)

    // 进后台时播放中则显示迷你播放器
    fun onAppBackgrounded() {
        appInForeground = false
        maybeShowMiniPlayer()
    }

    // 回前台重置隐藏并移除迷你播放器
    fun onAppForegrounded() {
        appInForeground = true
        // 重置临时隐藏状态，下次后台可再唤起
        miniPlayerTemporarilyHidden = false
        dismissMiniPlayer()
        // 回前台校正音频信息与当前曲目一致
        playbackState.reconcileTrackFormatInfo(context)
    }

    fun release() {
        prefsJobs.forEach { it.cancel() }
        prefsJobs.clear()
        scope.cancel()
        dismissMiniPlayer()
        externalPlaybackLoader.release()
    }

    /** 结束整个应用：停服务后杀死进程；中转残留交由存储页手动清理 */
    fun exitApplication() {
        dismissMiniPlayer()
        externalPlaybackLoader.release()
        context.stopService(Intent(context, MusicPlaybackService::class.java))
        exitScope.launch { Process.killProcess(Process.myPid()) }
    }

    private fun maybeShowMiniPlayer() {
        if (appInForeground) return
        if (miniPlayerTemporarilyHidden) return
        if (miniPlayerManager != null) return
        if (!miniPlayerEnabled) return
        if (!playbackState.isPlaying) return
        showMiniPlayer()
    }
}
