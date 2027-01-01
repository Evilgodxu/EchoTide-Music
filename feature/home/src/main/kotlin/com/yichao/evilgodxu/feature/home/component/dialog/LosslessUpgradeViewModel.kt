package com.yichao.evilgodxu.feature.home.component.dialog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 无损升级对话框的数据出口：候选搜索、后台升级启动与状态读取，生产实现桥接播放状态，测试可替换为 fake */
internal interface LosslessUpgradeSource {
    fun snapshot(): LosslessUpgradeUiState

    fun observe(): Flow<LosslessUpgradeUiState>

    fun setSource(source: MusicSearchSource)

    suspend fun searchCandidates()

    // 启动后台升级并立即返回；已在升级中或曲目不可升级时返回 false
    fun startUpgrade(candidateId: Long): Boolean
}

/** 无损升级对话框状态持有者：候选搜索随打开/曲目/来源触发，确认升级后关闭弹窗转入后台 */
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
        if (source.snapshot().isSearching) return
        searchJob?.cancel()
        selectedCandidateId.value = null
        searchJob = viewModelScope.launch { source.searchCandidates() }
    }

    fun onSourceSelect(selected: MusicSearchSource) {
        if (selected == source.snapshot().source) return
        source.setSource(selected)
    }

    fun onCandidateSelect(candidate: NeteaseSongSearchResult) {
        selectedCandidateId.value = candidate.id
    }

    fun onConfirm() {
        val candidateId = selectedCandidateId.value ?: return
        // 后台升级启动成功后立即关闭弹窗，进度由音频信息条展示；失败不关闭供重选
        if (!source.startUpgrade(candidateId)) return
        selectedCandidateId.value = null
        dismissRequested.value = true
    }

    fun onDismissRequest() {
        dismissRequested.value = true
    }

    fun onDismissHandled() {
        dismissRequested.value = false
    }
}
