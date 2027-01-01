package com.yichao.evilgodxu.core.data.panel

import android.content.Context
import android.net.Uri
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.api.inheritReadings
import com.yichao.evilgodxu.core.data.api.inheritTranslations
import com.yichao.evilgodxu.core.data.metadata.MusicMetadataCache
import com.yichao.evilgodxu.core.data.metadata.MusicMetadataWriter
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

suspend fun searchLyricsCandidates(
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    source: MusicSearchSource,
) {
    val probeToken = playbackState.lyricsCandidateProbeToken + 1
    playbackState.lyricsCandidateProbeToken = probeToken
    playbackState.lyricsCandidateFeatures = emptyMap()
    playbackState.isLyricsSearching = true
    playbackState.lyricsCandidates = emptyList()
    playbackState.lyricsRefreshError = null
    try {
        val candidates = rankTrackCandidates(
            track.title,
            track.artist,
            searchSingleSourceCandidates(
                playbackState.proxySourceStore, source, track.title, track.artist,
            ),
            track.duration,
        ).take(30)
        playbackState.lyricsCandidates = candidates
        // 候选先展示，歌词能力标签在后台逐项探测补齐
        playbackState.isLyricsSearching = false
        if (candidates.isNotEmpty()) {
            probeLyricsCandidates(playbackState, candidates, probeToken)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CrashLogManager.logException("LyricsMatching", "搜索歌词候选失败: 歌曲=${track.title}", e)
        playbackState.lyricsCandidates = emptyList()
    } finally {
        playbackState.isLyricsSearching = false
    }
}

// 歌词同步内嵌进音频文件，缓存丢失仍可恢复
suspend fun embedLyricsText(context: Context, track: MusicTrack, lyricsText: String) {
    if (lyricsText.isBlank()) return
    MusicMetadataWriter.writeLyricsToSource(context, track, lyricsText)
}

// 歌词候选：代理优先，失败回退平台内置接口
suspend fun applyLyricsCandidate(
    context: Context,
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    candidate: NeteaseSongSearchResult,
): Boolean {
    playbackState.isLyricsRefreshing = true
    playbackState.lyricsRefreshError = null
    return try {
        val updated = withContext(Dispatchers.IO) {
            // 代理与平台结果取长补短：缺译文或注音时互相补齐
            val selected = fetchCandidateLyrics(playbackState, candidate)?.takeIf { it.isNotEmpty() }
                ?: return@withContext null
            // 刷新整曲歌词时，新结果缺译文或注音则沿用旧歌词
            val lines = inheritReadings(inheritTranslations(selected, track.lyricLines), track.lyricLines)
            val path = MusicMetadataCache.saveLyrics(context, track.title, track.artist, lines).orEmpty()
            if (path.isBlank()) return@withContext null
            embedLyricsText(context, track, MusicMetadataCache.encodeLyrics(lines))
            track.copy(
                lyricCachePath = path,
                lyricLines = lines,
                neteaseId = candidate.id,
                neteaseCoverUrl = candidate.coverUrl.orEmpty(),
                // 清掉匹配失败标记，避免挡住重启恢复
                lyricFailed = false,
            )
        } ?: return false
        withContext(Dispatchers.Main) {
            playbackState.updateTrack(updated)
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CrashLogManager.logException("LyricsMatching", "应用歌词候选失败: 歌曲=${track.title} 路径=${track.path}", e)
        false
    } finally {
        withContext(NonCancellable + Dispatchers.Main) {
            playbackState.isLyricsRefreshing = false
        }
    }
}

suspend fun applyLocalLyrics(
    context: Context,
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    uri: Uri,
): Boolean {
    return try {
        val updated = withContext(Dispatchers.IO) {
            val text = context.contentResolver.openInputStream(uri)
                ?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: return@withContext null
            val lines = MusicMetadataCache.parseLyricsText(text)
            if (lines.isEmpty()) return@withContext null
            val path = MusicMetadataCache.saveLyrics(context, track.title, track.artist, lines).orEmpty()
            if (path.isBlank()) return@withContext null
            embedLyricsText(context, track, MusicMetadataCache.encodeLyrics(lines))
            track.copy(lyricCachePath = path, lyricLines = lines, lyricFailed = false)
        } ?: return false
        withContext(Dispatchers.Main) {
            playbackState.updateTrack(updated)
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CrashLogManager.logException("LyricsMatching", "导入本地歌词失败: 歌曲=${track.title}", e)
        false
    }
}

