package com.yichao.evilgodxu.data.music.panel

import android.content.Context
import android.net.Uri
import com.yichao.evilgodxu.data.music.api.fetchPlatformLyrics
import com.yichao.evilgodxu.data.music.api.hasAnyTranslation
import com.yichao.evilgodxu.data.music.api.inheritTranslations
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataCache
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataWriter
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.playback.MusicPlaybackState
import com.yichao.evilgodxu.data.music.proxy.ProxySourceEngine
import com.yichao.evilgodxu.log.CrashLogManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun searchLyricsCandidates(
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    source: MusicSearchSource,
) {
    playbackState.isLyricsSearching = true
    playbackState.lyricsCandidates = emptyList()
    playbackState.lyricsRefreshError = null
    try {
        playbackState.lyricsCandidates = searchSingleSourceCandidates(
            playbackState.proxySourceStore, source, track.title, track.artist,
        )
            .filter { matchesTrackTitle(track.title, it) }
            .take(30)
    } catch (e: Exception) {
        CrashLogManager.logException("LyricsMatching", "搜索歌词候选失败: 歌曲=${track.title}", e)
        playbackState.lyricsCandidates = emptyList()
    } finally {
        playbackState.isLyricsSearching = false
    }
}

// 歌词同步内嵌进音频文件，缓存丢失仍可恢复
internal suspend fun embedLyricsText(context: Context, track: MusicTrack, lyricsText: String) {
    if (lyricsText.isBlank()) return
    MusicMetadataWriter.writeLyricsToSource(context, track, lyricsText)
}

// 歌词候选：代理优先，失败回退平台内置接口
internal suspend fun applyLyricsCandidate(
    context: Context,
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    candidate: NeteaseSongSearchResult,
): Boolean {
    playbackState.isLyricsRefreshing = true
    playbackState.lyricsRefreshError = null
    return try {
        val updated = withContext(Dispatchers.IO) {
            // 代理与平台结果取长补短：任一方缺译文都从另一方补齐，代理为空直接走平台
            val proxyLines = ProxySourceEngine.lyricLines(playbackState.proxySourceStore, candidate)
                ?.takeIf { it.isNotEmpty() }
            val platformLines = if (proxyLines == null || !proxyLines.hasAnyTranslation()) {
                fetchPlatformLyrics(candidate).takeIf { it.isNotEmpty() }
            } else {
                null
            }
            val fetched = when {
                proxyLines == null -> platformLines
                platformLines == null -> proxyLines
                else -> inheritTranslations(proxyLines, platformLines)
            }
            if (fetched.isNullOrEmpty()) return@withContext null
            // 刷新整曲歌词时，新结果缺译文则沿用旧歌词译文
            val lines = inheritTranslations(fetched, track.lyricLines)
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
    } catch (e: Exception) {
        CrashLogManager.logException("LyricsMatching", "应用歌词候选失败: 歌曲=${track.title} 路径=${track.path}", e)
        false
    } finally {
        withContext(Dispatchers.Main) {
            playbackState.isLyricsRefreshing = false
        }
    }
}

internal suspend fun applyLocalLyrics(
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
    } catch (e: Exception) {
        CrashLogManager.logException("LyricsMatching", "导入本地歌词失败: 歌曲=${track.title}", e)
        false
    }
}

