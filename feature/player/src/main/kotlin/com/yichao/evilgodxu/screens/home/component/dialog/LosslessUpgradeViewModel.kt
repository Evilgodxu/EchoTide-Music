package com.yichao.evilgodxu.screens.home.component.dialog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 无损升级对话框的数据出口：候选搜索、升级执行与状态写入，生产实现桥接播放状态，测试可替换为 fake */
internal interface LosslessUpgradeSource {
    fun snapshot(): LosslessUpgradeUiState

    fun observe(): Flow<LosslessUpgradeUiState>

    fun setSource(source: MusicSearchSource)

    suspend fun searchCandidates()

    suspend fun upgrade(candidateId: Long): Boolean

    fun beginUpgrade()

    fun finishUpgradeSuccess()

    fun finishUpgradeFailure(message: String)

    // 升级失败的提示文案
    val upgradeFailedMessage: String
}

/** 无损升级对话框状态持有者：候选搜索随打开/曲目/来源触发，升级中锁定关闭与选择 */
internal class LosslessUpgradeViewModel(
    private val source: LosslessUpgradeSource,
) : ViewModel() {

    private val selectedCandidateId = MutableStateFlow<Long?>(null)
    private val dismissRequested = MutableStateFlow(false)

    // 自动搜索与刷新共用：新搜索取代旧任务，关闭对话框即取消
    private var searchJob: Job? = null

    val uiState: StateFlow<LosslessUpgradeUiState> = combine(
        source.observe(),
        selectedCandidateId,
        dismissRequested,
    ) { state, selectedId, dismiss ->
        state.copy(selectedCandidateId = selectedId, dismissRequested = dismiss)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    // 打开或曲目/来源变化时调用；关闭时取消在途搜索
    fun onSearchTriggered(active: Boolean) {
        searchJob?.cancel()
        searchJob = null
        selectedCandidateId.value = null
        if (!active) return
        searchJob = viewModelScope.launch { source.searchCandidates() }
    }

    fun onRefresh() {
        val current = source.snapshot()
        if (current.isSearching || current.busy) return
        searchJob?.cancel()
        selectedCandidateId.value = null
        searchJob = viewModelScope.launch { source.searchCandidates() }
    }

    fun onSourceSelect(selected: MusicSearchSource) {
        if (selected == source.snapshot().source) return
        source.setSource(selected)
    }

    fun onCandidateSelect(candidate: NeteaseSongSearchResult) {
        if (source.snapshot().busy) return
        selectedCandidateId.value = candidate.id
    }

    fun onConfirm() {
        val candidateId = selectedCandidateId.value ?: return
        if (source.snapshot().busy) return
        source.beginUpgrade()
        viewModelScope.launch {
            val success = source.upgrade(candidateId)
            if (success) {
                selectedCandidateId.value = null
                source.finishUpgradeSuccess()
                dismissRequested.value = true
            } else {
                source.finishUpgradeFailure(source.upgradeFailedMessage)
            }
        }
    }

    // 升级中不可关闭，失败保留供重试
    fun onDismissRequest() {
        if (source.snapshot().busy) return
        dismissRequested.value = true
    }

    fun onDismissHandled() {
        dismissRequested.value = false
    }
}