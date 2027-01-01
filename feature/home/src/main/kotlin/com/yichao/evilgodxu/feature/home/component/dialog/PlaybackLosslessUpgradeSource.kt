package com.yichao.evilgodxu.feature.home.component.dialog

import com.yichao.evilgodxu.core.data.download.startLosslessUpgrade
import com.yichao.evilgodxu.core.data.panel.searchLosslessUpgradeCandidates
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.ui.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 合并曲目快照与搜索面板状态流，向无损升级对话框供数
internal class PlaybackLosslessUpgradeSource(
    private val playbackState: MusicPlaybackState,
) : LosslessUpgradeSource {

    override fun snapshot(): LosslessUpgradeUiState = LosslessUpgradeUiState(
        trackId = playbackState.currentTrack?.id,
        source = playbackState.losslessUpgradeSource,
        isSearching = playbackState.isLosslessUpgradeSearching,
        candidates = playbackState.losslessUpgradeCandidates,
    )

    override fun observe(): Flow<LosslessUpgradeUiState> =
        observeSnapshot(playbackState.stateFlow, playbackState.searchPanelState) { snapshot() }

    override fun setSource(source: MusicSearchSource) {
        playbackState.losslessUpgradeSource = source
    }

    override suspend fun searchCandidates() {
        val track = playbackState.currentTrack ?: return
        searchLosslessUpgradeCandidates(playbackState, track, playbackState.losslessUpgradeSource)
    }

    override fun startUpgrade(candidateId: Long): Boolean {
        val track = playbackState.currentTrack ?: return false
        val candidate = playbackState.losslessUpgradeCandidates.firstOrNull { it.id == candidateId } ?: return false
        return startLosslessUpgrade(playbackState, track, candidate)
    }
}
