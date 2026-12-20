package com.yichao.evilgodxu.data.music.analysis

import android.content.Context
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.log.CrashLogManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 批量增益计算的三个阶段：确认、处理中、已结束 */
enum class GainBatchStage { CONFIRM, RUNNING, FINISHED }

data class GainBatchState(
    // 对话框是否在屏幕上；处理中可以收起，任务继续
    val visible: Boolean = false,
    val stage: GainBatchStage = GainBatchStage.CONFIRM,
    val total: Int = 0,
    val done: Int = 0,
    // 正在处理的曲名，卡住时用户能看出停在哪首
    val currentTitle: String = "",
    val failed: Int = 0,
    // 默认跳过已有增益标签的曲目，关闭后全部重算
    val skipComputed: Boolean = true,
    // 开跑前筛掉已计算曲目，避免进度把跳过的也算进去
    val filtering: Boolean = false,
) {
    val running: Boolean get() = stage == GainBatchStage.RUNNING

    /** 完成比例；还没开跑、筛选或总数未知时按不确定态 */
    val fraction: Float?
        get() = if (stage == GainBatchStage.RUNNING && !filtering && total > 0) {
            done.toFloat() / total
        } else {
            null
        }
}

/**
 * 批量增益计算的进程级持有者：任务跑在应用作用域，
 * 收起对话框或离开设置页都不中断，回来还能接着看进度。
 */
class ReplayGainBatchController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val libraryTracks: () -> List<MusicTrack>,
    /** 标签改写完成后通知播放侧作废旧值 */
    private val onApplied: () -> Unit,
) {

    private val _state = MutableStateFlow(GainBatchState())
    val state: StateFlow<GainBatchState> = _state.asStateFlow()

    private var job: Job? = null

    /** 打开对话框先停在确认：整库重写文件前给出曲目数，避免误触 */
    fun open() {
        if (job?.isActive == true) {
            _state.update { it.copy(visible = true) }
            return
        }
        _state.value = GainBatchState(
            visible = true,
            stage = GainBatchStage.CONFIRM,
            total = ReplayGainBatch.targets(libraryTracks()).size,
        )
    }

    /** 确认阶段切换是否跳过已计算曲目 */
    fun toggleSkipComputed() {
        if (_state.value.stage != GainBatchStage.CONFIRM) return
        _state.update { it.copy(skipComputed = !it.skipComputed) }
    }

    fun start() {
        if (job?.isActive == true) return
        val candidates = ReplayGainBatch.targets(libraryTracks())
        if (candidates.isEmpty()) {
            _state.update { it.copy(total = 0) }
            return
        }
        val skipComputed = _state.value.skipComputed
        _state.value = GainBatchState(
            visible = true,
            stage = GainBatchStage.RUNNING,
            total = candidates.size,
            skipComputed = skipComputed,
            filtering = skipComputed,
        )
        job = scope.launch {
            try {
                val tracks = if (skipComputed) {
                    ReplayGainBatch.uncomputed(context, candidates).also { remaining ->
                        _state.update { it.copy(total = remaining.size, filtering = false) }
                    }
                } else {
                    candidates
                }
                if (tracks.isEmpty()) {
                    _state.update {
                        it.copy(
                            stage = GainBatchStage.FINISHED,
                            total = 0,
                            done = 0,
                            failed = 0,
                            currentTitle = "",
                            filtering = false,
                        )
                    }
                    return@launch
                }
                val summary = ReplayGainBatch.run(context, tracks) { progress ->
                    _state.update {
                        it.copy(
                            stage = GainBatchStage.RUNNING,
                            total = progress.total,
                            done = progress.done,
                            currentTitle = progress.title,
                        )
                    }
                }
                _state.update {
                    it.copy(
                        stage = GainBatchStage.FINISHED,
                        done = summary.total,
                        failed = summary.failed,
                        currentTitle = "",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogManager.logException("ReplayGainBatchController", "批量增益计算失败", e)
                // 中断时剩余的曲目都没处理，一并计入失败，避免报成全部成功
                _state.update {
                    it.copy(
                        stage = GainBatchStage.FINISHED,
                        failed = it.failed + (it.total - it.done).coerceAtLeast(0),
                        done = it.total,
                        currentTitle = "",
                        filtering = false,
                    )
                }
            } finally {
                onApplied()
            }
        }
    }

    /** 收起对话框：处理中只隐藏，否则等于放弃这次结果 */
    fun dismiss() {
        if (job?.isActive == true) {
            _state.update { it.copy(visible = false) }
        } else {
            _state.value = GainBatchState()
        }
    }
}