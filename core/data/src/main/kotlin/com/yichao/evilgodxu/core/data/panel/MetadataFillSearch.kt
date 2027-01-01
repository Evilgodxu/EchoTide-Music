package com.yichao.evilgodxu.core.data.panel

import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import kotlinx.coroutines.CancellationException

/** 元数据候选：按标题/歌手搜索，不按有无封面过滤 */
suspend fun searchMetadataCandidates(
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    source: MusicSearchSource,
) {
    playbackState.isMetadataFillSearching = true
    playbackState.metadataFillCandidates = emptyList()
    try {
        playbackState.metadataFillCandidates = metadataFillCandidates(playbackState, track, source)
    } finally {
        playbackState.isMetadataFillSearching = false
    }
}

/** 取回候选但不写播放状态；搜索口径只此一处 */
suspend fun metadataFillCandidates(
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    source: MusicSearchSource,
): List<NeteaseSongSearchResult> = try {
    rankTrackCandidates(
        track.title,
        track.artist,
        searchSingleSourceCandidates(
            playbackState.proxySourceStore, source, track.title, track.artist,
        ),
        track.duration,
    ).take(CANDIDATE_LIMIT)
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    CrashLogManager.logException("MetadataFill", "搜索补全候选失败: 歌曲=${track.title}", e)
    emptyList()
}

// 候选上限：横向滚动，超出不会翻完
private const val CANDIDATE_LIMIT = 30
