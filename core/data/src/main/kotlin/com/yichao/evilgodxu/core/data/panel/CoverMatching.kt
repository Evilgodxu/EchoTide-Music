package com.yichao.evilgodxu.core.data.panel

import androidx.core.net.toUri
import android.content.Context
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.api.NeteaseMusicApi
import com.yichao.evilgodxu.core.data.metadata.MusicMetadataWriter
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.proxy.ProxySourceEngine
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.core.model.RecentCover
import com.yichao.evilgodxu.core.permission.hasAllFilesAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun searchCoverCandidates(
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    source: MusicSearchSource,
) {
    playbackState.isCoverSearching = true
    playbackState.coverCandidates = emptyList()
    try {
        playbackState.coverCandidates = rankTrackCandidates(
            track.title,
            track.artist,
            searchSingleSourceCandidates(
                playbackState.proxySourceStore, source, track.title, track.artist,
            ).filter { !it.coverUrl.isNullOrBlank() || !it.coverId.isNullOrBlank() },
            track.duration,
        ).take(30)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CrashLogManager.logException("CoverMatching", "搜索封面候选失败: 歌曲=${track.title}", e)
        playbackState.coverCandidates = emptyList()
    } finally {
        playbackState.isCoverSearching = false
    }
}

suspend fun applyCoverCandidate(
    context: Context,
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    candidate: NeteaseSongSearchResult,
): Boolean {
    return try {
        val writeSuccess = withContext(Dispatchers.IO) {
            // 代理优先按 coverId 换封面，失败回退封面直链
            val bytes = ProxySourceEngine.coverBytes(playbackState.proxySourceStore, candidate)
                ?: NeteaseMusicApi.loadCoverBytes(candidate.coverUrl.orEmpty())
                ?: return@withContext false
            // 按容器格式写封面，旧缩略图作废
            MusicMetadataWriter.writeCover(context, track, bytes)
        }
        if (!writeSuccess) return false
        withContext(Dispatchers.Main) {
            // 封面已写入文件，清掉在线封面地址
            playbackState.updateTrack(track.copy(neteaseId = candidate.id, neteaseCoverUrl = ""))
            playbackState.coverCache.bumpCoverRevision()
            playbackState.coverCandidates = emptyList()
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CrashLogManager.logException("CoverMatching", "应用封面候选失败: 歌曲=${track.title} 路径=${track.path}", e)
        false
    }
}

/** 应用本地相册封面：写回文件、清在线封面地址、作废旧缩略图 */
suspend fun applyLocalCover(
    context: Context,
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    cover: RecentCover,
): Boolean = withContext(Dispatchers.IO) {
    try {
        // 写音频文件需全部文件访问，缺权限则放弃
        if (!hasAllFilesAccess()) return@withContext false
        val bytes = context.contentResolver.openInputStream(cover.uri.toUri())?.use { it.readBytes() } ?: return@withContext false
        // 写入文件后系统重建缩略图，并作废旧缩略图
        val writeSuccess = MusicMetadataWriter.writeCover(context, track, bytes)
        if (!writeSuccess) return@withContext false
        withContext(Dispatchers.Main) {
            // 清掉在线封面地址，改用文件内封面
            playbackState.updateTrack(track.copy(neteaseCoverUrl = ""))
            playbackState.coverCache.bumpCoverRevision()
            playbackState.setLocalCoverCandidates(emptyList())
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CrashLogManager.logException("CoverMatching", "应用本地封面失败: 歌曲=${track.title} 路径=${track.path}", e)
        false
    }
}
