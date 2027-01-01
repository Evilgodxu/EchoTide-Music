package com.yichao.evilgodxu.feature.home.component.progress

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.core.model.AudioOutputDevice
import com.yichao.evilgodxu.core.model.AudioSignalPathFormat

/** 音频信息条展示的后台任务类型 */
internal enum class TrackFormatTaskKind { LosslessUpgrade, OnlineCache }

/** 当前曲目的后台任务进度；progress 为 null 表示准备中或总量未知 */
@Immutable
internal data class TrackFormatTaskProgress(
    val kind: TrackFormatTaskKind,
    val progress: Float?,
)

/** 进度条与音频信息条的界面快照：时间读数随轮询节奏刷新，格式随播放状态变化 */
@Immutable
internal data class ProgressUiState(
    // 展示曲目标识，作为进度动画作用域
    val displayTrackId: Long? = null,
    // 展示用总时长
    val durationMs: Long = 0L,
    // 展示用当前位置；播放器未就绪时为 0
    val positionMs: Long = 0L,
    // 可拖动跳转的播放器真实时长
    val seekableDurationMs: Long = 0L,
    // 归属当前曲目与音源的源格式，不符时为 null
    val format: AudioSignalPathFormat? = null,
    val outputDevice: AudioOutputDevice = AudioOutputDevice.Speaker,
    // 当前曲目正在执行的后台任务，非空时音频信息条改显任务进度
    val formatTask: TrackFormatTaskProgress? = null,
    // 无损升级累计失败次数（源侧事件标记，用于触发提示）
    val losslessUpgradeFailureSeq: Long = 0L,
    // 无损升级失败提示展示中，音频信息条短暂显示失败文案后自动恢复
    val losslessUpgradeFailed: Boolean = false,
    // 曲目弱于无损且可升级，点击格式条时据此请求升级
    val canUpgradeLossless: Boolean = false,
    // 一次性请求：已点击可升级的格式条，等待上层打开无损升级对话框
    val losslessUpgradeRequested: Boolean = false,
)
