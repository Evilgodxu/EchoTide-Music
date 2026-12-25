package com.yichao.evilgodxu.screens.home.component.analysis

import android.content.Context
import com.yichao.evilgodxu.data.music.playback.format.trackFormatCategory
import com.yichao.evilgodxu.data.music.metadata.MetadataEnricher
import com.yichao.evilgodxu.data.music.playback.queue.switchToPlaylistQueue
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.ui.component.observeSnapshot
import com.yichao.evilgodxu.data.playlist.PlaylistSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

// 曲库与队列过滤是 Compose 快照态，改以状态流通知，经 observeSnapshot 转成数据流供 ViewModel 消费
internal class PlaybackLibraryAnalysisSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
    private val metadataEnricher: MetadataEnricher,
) : LibraryAnalysisSource {

    override fun snapshot(): LibraryAnalysisUiState = LibraryAnalysisUiState(
        // 全量统计，切过滤来源时范围不变
        stats = analyzeLibraryFormats(context, playbackState.libraryTracks),
        currentKey = playbackState.queueFilter?.key,
    )

    override fun observe(): Flow<LibraryAnalysisUiState> = observeSnapshot(playbackState.stateFlow) { snapshot() }

    override fun selectFormat(stat: FormatStat) {
        // 切队列用播放器全局作用域：面板收起不取消在途切换
        playbackState.playbackScope.launch {
            val tracks = playbackState.libraryTracks.filter { trackFormatCategory(context, it) == stat.name }
            switchToPlaylistQueue(
                context = context,
                state = playbackState,
                tracks = tracks,
                source = PlaylistSource(formatSourceKey(stat.key), stat.name),
                metadataEnricher = metadataEnricher,
            )
        }
    }
}