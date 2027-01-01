package com.yichao.evilgodxu.feature.home.component.progress

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 进度条与音频信息条的数据出口：生产实现桥接播放状态，测试可替换为 fake */
internal interface ProgressSource {
    fun snapshot(): ProgressUiState

    fun observe(): Flow<ProgressUiState>

    // 按播放器坐标定位并起播
    fun seekTo(positionMs: Long)
}

// 无损升级失败文案在音频信息条上的展示时长
internal const val UPGRADE_FAILURE_DURATION_MS = 3_000L

/** 进度条状态持有者：展示快照、拖动跳转与无损升级请求 */
internal class ProgressViewModel(
    private val source: ProgressSource,
) : ViewModel() {

    // 无损升级对话框由页面持有，这里只发一次性请求
    private val upgradeRequest = MutableStateFlow(false)
    private val initialFailureSeq = source.snapshot().losslessUpgradeFailureSeq
    private val upgradeFailureVisible = MutableStateFlow(false)
    private var failureDismissJob: Job? = null

    private val observedState: StateFlow<ProgressUiState> =
        source.observe().stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    val uiState: StateFlow<ProgressUiState> = combine(
        observedState,
        upgradeRequest,
        upgradeFailureVisible,
    ) { state, requested, failureVisible ->
        state.copy(losslessUpgradeRequested = requested, losslessUpgradeFailed = failureVisible)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    init {
        // 失败序号递增时短暂提示，超时恢复格式信息；提示期内再失败则取消旧计时重新计时
        viewModelScope.launch {
            observedState
                .map { it.losslessUpgradeFailureSeq }
                .distinctUntilChanged()
                .collect { seq ->
                    failureDismissJob?.cancel()
                    if (seq == initialFailureSeq) {
                        upgradeFailureVisible.value = false
                    } else {
                        upgradeFailureVisible.value = true
                        failureDismissJob = viewModelScope.launch {
                            delay(UPGRADE_FAILURE_DURATION_MS)
                            upgradeFailureVisible.value = false
                        }
                    }
                }
        }
    }

    // 点击格式条：仅在曲目可升级时发出请求，其余情况只当普通点击
    fun onFormatClick() {
        if (source.snapshot().canUpgradeLossless) upgradeRequest.value = true
    }

    fun onLosslessUpgradeHandled() {
        upgradeRequest.value = false
    }

    // 松手跳转：比例换算为播放器坐标后定位，未知总时长时不跳
    fun onSeek(fraction: Float) {
        val state = source.snapshot()
        if (state.seekableDurationMs <= 0L) return
        val target = (fraction * state.seekableDurationMs).toLong()
            .coerceIn(0L, state.seekableDurationMs)
        source.seekTo(target)
    }
}
