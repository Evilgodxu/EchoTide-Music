package com.yichao.evilgodxu.screens.home.component.progress

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.playback.AudioOutputDevice
import com.yichao.evilgodxu.data.music.playback.AudioSignalPathFormat

/** 进度条与音频信息条的界面快照：时间读数随轮询节奏刷新，格式与混音态随播放状态变化 */
@Immutable
internal data class ProgressUiState(
    // 展示曲目标识，作为进度动画作用域：混音预览切到 B 即贴合 B
    val displayTrackId: Long? = null,
    // 展示用总时长（预览期取展示曲目时长）
    val durationMs: Long = 0L,
    // 展示用当前位置；播放器未就绪时为 0
    val positionMs: Long = 0L,
    // 可拖动跳转的播放器真实时长
    val seekableDurationMs: Long = 0L,
    // 归属当前曲目与音源的源格式，不符时为 null
    val format: AudioSignalPathFormat? = null,
    val outputDevice: AudioOutputDevice = AudioOutputDevice.Speaker,
    // 自动混音重叠进行中：格式条高亮与混音提示据此切换
    val isMixing: Boolean = false,
    // 曲目弱于无损且可升级，点击格式条时据此请求升级
    val canUpgradeLossless: Boolean = false,
    // 一次性请求：已点击可升级的格式条，等待上层打开无损升级对话框
    val losslessUpgradeRequested: Boolean = false,
)