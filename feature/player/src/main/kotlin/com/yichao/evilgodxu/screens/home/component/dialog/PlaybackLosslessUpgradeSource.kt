package com.yichao.evilgodxu.screens.home.component.dialog

import android.content.Context
import com.yichao.evilgodxu.feature.player.R
import com.yichao.evilgodxu.data.music.download.upgradeTrackToLossless
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.panel.searchLosslessUpgradeCandidates
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.ui.common.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 当前曲仍是 Compose 快照态，升级字段已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackLosslessUpgradeSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
) : LosslessUpgradeSource {

    override fun snapshot(): LosslessUpgradeUiState = LosslessUpgradeUiState(
        trackId = playbackState.currentTrack?.id,
        source = playbackState.losslessUpgradeSource,
        isSearching = playbackState.isLosslessUpgradeSearching,
        busy = playbackState.losslessUpgradeBusy,
        candidates = playbackState.losslessUpgradeCandidates,
        error = playbackState.losslessUpgradeError,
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

    override suspend fun upgrade(candidateId: Long): Boolean {
        val track = playbackState.currentTrack ?: return false
        val candidate = playbackState.losslessUpgradeCandidates.firstOrNull { it.id == candidateId } ?: return false
        return upgradeTrackToLossless(context, playbackState, track, candidate)
    }

    override fun beginUpgrade() {
        playbackState.losslessUpgradeBusy = true
        playbackState.losslessUpgradeError = null
    }

    override fun finishUpgradeSuccess() {
        playbackState.losslessUpgradeBusy = false
        playbackState.losslessUpgradeError = null
        playbackState.losslessUpgradeCandidates = emptyList()
    }

    override fun finishUpgradeFailure(message: String) {
        playbackState.losslessUpgradeBusy = false
        playbackState.losslessUpgradeError = message
    }

    override val upgradeFailedMessage: String
        get() = context.getString(R.string.home_upgrade_lossless_failed)
}