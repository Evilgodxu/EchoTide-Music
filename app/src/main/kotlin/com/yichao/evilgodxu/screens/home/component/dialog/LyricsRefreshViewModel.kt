package com.yichao.evilgodxu.screens.home.component.dialog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 歌词刷新对话框的数据出口：候选搜索与应用、来源与错误写入，生产实现桥接播放状态，测试可替换为 fake */
internal interface LyricsRefreshSource {
    fun snapshot(): LyricsRefreshUiState

    fun observe(): Flow<LyricsRefreshUiState>

    fun setSource(source: MusicSearchSource)

    suspend fun searchCandidates(source: MusicSearchSource)

    suspend fun applyCandidate(candidateId: Long): Boolean

    fun clearCandidates()

    fun setError(message: String?)

    // 应用歌词失败的提示文案
    val applyFailedMessage: String
}

/** 歌词刷新对话框状态持有者：打开后以当前曲目为目标搜索，曲目切换即失效，确认时应用选中候选 */
internal class LyricsRefreshViewModel(
    private val source: LyricsRefreshSource,
) : ViewModel() {

    private val visible = MutableStateFlow(false)
    private val targetTrackId = MutableStateFlow<Long?>(null)
    private val selectedCandidateId = MutableStateFlow<Long?>(null)

    val uiState: StateFlow<LyricsRefreshUiState> = combine(
        source.observe(),
        visible,
        targetTrackId,
        selectedCandidateId,
    ) { state, isVisible, targetId, selectedId ->
        state.copy(visible = isVisible, targetTrackId = targetId, selectedCandidateId = selectedId)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    // 长按菜单「在线搜索」：打开并以当前曲目为刷新目标，按当前来源搜候选
    fun onOpen() {
        val current = source.snapshot()
        val trackId = current.currentTrackId ?: return
        targetTrackId.value = trackId
        visible.value = true
        selectedCandidateId.value = null
        viewModelScope.launch { source.searchCandidates(current.source) }
    }

    // 目标曲目已切走就不再操作，避免把歌词应用到另一首歌
    private fun isTargetCurrent(current: LyricsRefreshUiState): Boolean =
        current.currentTrackId != null && current.currentTrackId == targetTrackId.value

    fun onSourceSelected(selected: MusicSearchSource) {
        val current = source.snapshot()
        if (!isTargetCurrent(current) || selected == current.source) return
        source.setSource(selected)
        selectedCandidateId.value = null
        viewModelScope.launch { source.searchCandidates(selected) }
    }

    fun onRefresh() {
        val current = source.snapshot()
        if (!isTargetCurrent(current)) return
        selectedCandidateId.value = null
        viewModelScope.launch { source.searchCandidates(current.source) }
    }

    fun onCandidateSelected(candidate: NeteaseSongSearchResult) {
        selectedCandidateId.value = candidate.id
    }

    fun onConfirm() {
        val candidateId = selectedCandidateId.value ?: return
        if (!isTargetCurrent(source.snapshot())) return
        viewModelScope.launch {
            val success = source.applyCandidate(candidateId)
            if (success) {
                visible.value = false
                selectedCandidateId.value = null
                source.clearCandidates()
            } else {
                source.setError(source.applyFailedMessage)
            }
        }
    }

    fun onCancel() {
        visible.value = false
        selectedCandidateId.value = null
        source.clearCandidates()
        source.setError(null)
    }
}