package com.yichao.evilgodxu.syncplayback

import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.panel.rankTrackCandidates
import com.yichao.evilgodxu.data.music.panel.trackCandidateScore

internal data class SyncMatchQuery(
    val title: String,
    val artist: String,
    val durationMs: Long = 0L,
) {
    val isUsable: Boolean get() = title.isNotBlank()
}

// 外部会话元数据可能夹带 nil/空白，先统一收敛
internal fun buildSyncMatchQuery(title: String?, artist: String?, durationMs: Long): SyncMatchQuery =
    SyncMatchQuery(
        title = title.orEmpty().trim(),
        artist = artist.orEmpty().trim(),
        durationMs = durationMs.coerceAtLeast(0L),
    )

/**
 * 本地曲库匹配：借用在线搜索同一套标题/歌手/时长权重，避免两边口径漂移。
 */
internal fun matchLocalTrack(tracks: List<MusicTrack>, query: SyncMatchQuery): MusicTrack? {
    if (!query.isUsable) return null
    var bestScore: Int? = null
    var bestTrack: MusicTrack? = null
    for (track in tracks) {
        if (!track.isLocalAudioSource) continue
        if (track.title.isBlank()) continue
        val score = trackCandidateScore(
            title = query.title,
            artist = query.artist,
            durationMs = query.durationMs,
            result = NeteaseSongSearchResult(
                id = track.id,
                title = track.title,
                artist = track.artist,
                coverUrl = null,
                duration = track.duration,
            ),
        ) ?: continue
        if (bestScore == null || score > bestScore) {
            bestScore = score
            bestTrack = track
        }
    }
    return bestTrack
}

// 多源候选合并后统一排序，取最可信的一首
internal fun rankOnlineSyncCandidates(
    candidates: List<NeteaseSongSearchResult>,
    query: SyncMatchQuery,
): NeteaseSongSearchResult? {
    if (!query.isUsable || candidates.isEmpty()) return null
    return rankTrackCandidates(
        title = query.title,
        artist = query.artist,
        results = candidates,
        durationMs = query.durationMs,
    ).firstOrNull()
}