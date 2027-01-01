package com.yichao.evilgodxu.core.data.panel

import android.content.Context
import android.graphics.BitmapFactory
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.api.KugouMusicApi
import com.yichao.evilgodxu.core.data.api.KuwoMusicApi
import com.yichao.evilgodxu.core.data.api.MusicQuality
import com.yichao.evilgodxu.core.data.api.NeteaseMusicApi
import com.yichao.evilgodxu.core.data.api.QQMusicApi
import com.yichao.evilgodxu.core.data.api.ResolvedQualityPlayUrl
import com.yichao.evilgodxu.core.data.api.adaptiveCandidates
import com.yichao.evilgodxu.core.data.api.fetchPlatformLyrics
import com.yichao.evilgodxu.core.data.api.firstPlayableUrl
import com.yichao.evilgodxu.core.data.api.isHttpUrl
import com.yichao.evilgodxu.core.data.download.cacheToDownloads
import com.yichao.evilgodxu.core.data.metadata.MusicCoverLoader
import com.yichao.evilgodxu.core.data.metadata.MusicMetadataCache
import com.yichao.evilgodxu.core.data.metadata.remapCoverCaches
import com.yichao.evilgodxu.core.data.playback.search.OnlineQualityAttempt
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playback.state.playTrackAt
import com.yichao.evilgodxu.core.data.proxy.ProxySourceEngine
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.core.model.TrackSwitchKind
import com.yichao.evilgodxu.core.model.playlistTrackId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

suspend fun downloadAndPlay(
    context: Context,
    playbackState: MusicPlaybackState,
    result: NeteaseSongSearchResult,
    url: String,
) {
    playOnlineTrack(playbackState, result, url)

    val trackId = result.playlistTrackId
    // 后台取歌词，返回增强 LRC；异常返回 null
    val lyricsJob = playbackState.playbackScope.async(Dispatchers.IO) {
        try {
            val lines = ProxySourceEngine.lyricLines(playbackState.proxySourceStore, result)
                ?: fetchPlatformLyrics(result)
            if (lines.isEmpty()) return@async null
            val lyricPath = MusicMetadataCache.saveLyrics(context, result.title, result.artist, lines).orEmpty()
            withContext(Dispatchers.Main) {
                // updateTrack 同步持久化引用，否则重启丢失缓存
                val track = playbackState.playlist.firstOrNull { it.id == trackId } ?: return@withContext
                // 清掉失败标记，否则缓存被删不再重建
                playbackState.updateTrack(
                    track.copy(lyricCachePath = lyricPath, lyricLines = lines, lyricFailed = false)
                )
            }
            // 与缓存同一份增强 LRC，内嵌后可解析回来
            MusicMetadataCache.encodeLyrics(lines)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLogManager.logException("OnlineSearchPlayback", "获取在线歌词失败", e)
            null
        }
    }

    // 同步下载封面字节，由缓存流程内嵌进音频文件；到手即提前发布给封面链路
    val coverJob = playbackState.playbackScope.async(Dispatchers.IO) {
        try {
            // 代理优先按 coverId 换封面，失败回退直链
            val bytes = ProxySourceEngine.coverBytes(playbackState.proxySourceStore, result)
                ?: run {
                    val coverUrl = result.coverUrl?.takeIf { it.isNotBlank() } ?: return@run null
                    NeteaseMusicApi.loadCoverBytes(coverUrl)
                }
            if (bytes != null) publishOnlineCover(context, playbackState, trackId, bytes)
            bytes
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLogManager.logException("OnlineSearchPlayback", "下载在线封面失败: 歌曲=${result.title}", e)
            null
        }
    }

    // 记下首次尝试的封面与歌词任务：换档续试下载的新档文件沿用同一份字节内嵌元数据
    playbackState.searchPanel.qualityCoverJob = coverJob
    playbackState.searchPanel.qualityLyricsJob = lyricsJob
    startOnlineCaching(context, playbackState, result, url, coverJob, lyricsJob)
}

/**
 * 在线曲封面提前发布：封面字节通常先于音频缓存落盘，先把封面回填到统一封面缓存，
 * 背景取色与流动背景不必等音频文件下载、内嵌、入库这一整段窗口过去才拿到封面。
 */
private suspend fun publishOnlineCover(
    context: Context,
    playbackState: MusicPlaybackState,
    trackId: Long,
    bytes: ByteArray,
) {
    val bitmap = withContext(Dispatchers.Default) {
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Throwable) {
            null
        }
    } ?: return
    val track = withContext(Dispatchers.Main) {
        playbackState.currentTrack?.takeIf { it.id == trackId && it.isOnlinePlay }
    } ?: return
    try {
        MusicCoverLoader.publish(context, track, bitmap)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        CrashLogManager.logException("OnlineSearchPlayback", "发布在线封面失败: 歌曲=${track.title}", e)
        return
    }
    try {
        withContext(Dispatchers.Main) {
            // 曲目或来源已换（切歌、换档续试）则丢弃，避免把旧封面挂到新条目上
            val current = playbackState.currentTrack
            if (current?.id != trackId || current.audioUri != track.audioUri) return@withContext
            playbackState.coverCache.notifyCoverReady(track.audioUri)
            playbackState.artworkCache.cacheCurrentCoverAndColor(current)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        // 提前发布失败不影响封面字节透传给缓存内嵌
        CrashLogManager.logException("OnlineSearchPlayback", "通知在线封面就绪失败: 歌曲=${track.title}", e)
    }
}

// 写入队列并交给播放器；首次起播与换档续试共用
private suspend fun playOnlineTrack(
    playbackState: MusicPlaybackState,
    result: NeteaseSongSearchResult,
    url: String,
) {
    val trackId = result.playlistTrackId
    val track = MusicTrack(
        id = trackId,
        path = "",
        audioUri = url,
        title = result.title,
        artist = result.artist,
        duration = result.duration,
        albumId = 0L,
        // 仅网易云写 neteaseId，供重试匹配
        neteaseId = if (result.source == MusicSearchSource.NETEASE) result.id else 0L,
        neteaseCoverUrl = result.coverUrl.orEmpty(),
        isOnlinePlay = true,
    )

    withContext(Dispatchers.Main) {
        val existingIndex = playbackState.playlist.indexOfFirst { it.id == trackId }
        val targetIndex = if (existingIndex >= 0) {
            // 换音质须写回既有条目，否则新链接会被丢弃
            val previous = playbackState.playlist[existingIndex]
            val refreshed = previous.copy(
                audioUri = url,
                path = "",
                duration = result.duration,
                isOnlinePlay = true,
                neteaseCoverUrl = result.coverUrl.orEmpty(),
            )
            // 换档换链接但封面未变：把已发布封面与取色迁到新地址，避免背景掉色、封面闪占位
            if (previous.audioUri != url && previous.neteaseCoverUrl == result.coverUrl.orEmpty()) {
                withContext(Dispatchers.IO) { remapCoverCaches(playbackState.appContext, previous.audioUri, url) }
                playbackState.backgroundColors.remapUri(previous.audioUri, url)
            }
            val list = playbackState.playlist.toMutableList()
            list[existingIndex] = refreshed
            playbackState.playlist = list
            if (playbackState.currentTrack?.id == trackId) {
                playbackState.currentTrack = refreshed
            }
            // 有过滤时须回写默认队列，否则退回旧直链
            if (playbackState.queueFilter != null) {
                playbackState.defaultPlaylist = playbackState.defaultPlaylist.map { item ->
                    if (item.id == trackId) refreshed else item
                }
            }
            existingIndex
        } else {
            playbackState.playlist = playbackState.playlist + track
            playbackState.playlist.size - 1
        }
        // 类型须先于曲目状态记下，搜索结果起播为选曲
        playbackState.beginTrackSwitch(TrackSwitchKind.Select)
        playbackState.currentIndex = targetIndex
        playbackState.currentTrack = playbackState.playlist[targetIndex]
        playbackState.persistPlaylist()
        playTrackAt(playbackState.appContext, playbackState, targetIndex)
    }
}

// 缓存到下载目录；换档续试只带音频，歌词与封面沿用首次尝试
private fun startOnlineCaching(
    context: Context,
    playbackState: MusicPlaybackState,
    result: NeteaseSongSearchResult,
    url: String,
    coverJob: Deferred<ByteArray?>? = null,
    lyricsJob: Deferred<String?>? = null,
) {
    val trackId = result.playlistTrackId
    playbackState.playbackScope.launch(Dispatchers.IO) {
        // 按 ID 去重缓存任务，重复起播不再下载
        val started = synchronized(playbackState.cacheInProgressIds) {
            playbackState.cacheInProgressIds.add(trackId)
        }
        if (!started) return@launch
        try {
            cacheToDownloads(
                context, result, url, trackId, playbackState,
                playbackState.metadataEnricher, playbackState.playlistRefresher, coverJob, lyricsJob,
                onProgress = { progress ->
                    playbackState.downloadProgress.updateOnlineCacheProgress(trackId, progress)
                },
            )
        } finally {
            playbackState.cacheInProgressIds.remove(trackId)
            playbackState.downloadProgress.removeOnlineCacheProgress(trackId)
        }
    }
}

suspend fun enrichOnlineMetadata(
    context: Context,
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    result: NeteaseSongSearchResult,
) {
    if (track.neteaseId != 0L && track.lyricLines.isNotEmpty()) return
    try {
        val lyric = NeteaseMusicApi.lyric(result.id)
        val lyricPath = if (lyric.lines.isNotEmpty()) {
            MusicMetadataCache.saveLyrics(context, track.title, track.artist, lyric.lines).orEmpty()
        } else ""
        embedLyricsText(context, track, MusicMetadataCache.encodeLyrics(lyric.lines))
        withContext(Dispatchers.Main) {
            // 同步持久化引用，避免重启清理误删缓存
            val track = playbackState.playlist.firstOrNull { it.id == track.id } ?: return@withContext
            playbackState.updateTrack(
                track.copy(
                    neteaseId = result.id,
                    neteaseCoverUrl = result.coverUrl.orEmpty(),
                    lyricCachePath = lyricPath,
                    lyricLines = lyric.lines,
                    // 取到歌词才清失败标记，否则保留
                    lyricFailed = lyric.lines.isEmpty() && track.lyricFailed
                )
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CrashLogManager.logException("OnlineSearchPlayback", "获取在线元数据失败", e)
    }
}

suspend fun tryPlayLocalMatch(
    target: NeteaseSongSearchResult,
    playbackState: MusicPlaybackState,
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
): Boolean {
    val normalizedTitle = normalizeTitle(target.title)
    val normalizedArtist = normalizeTitle(target.artist)
    val localMatch = playbackState.playlist.firstOrNull { t ->
        t.path.isNotBlank() &&
        normalizeTitle(t.title) == normalizedTitle &&
        (normalizedArtist.isBlank() || normalizeTitle(t.artist) == normalizedArtist)
    } ?: return false
    val idx = playbackState.playlist.indexOfFirst { it.id == localMatch.id }
    if (idx < 0) return false
    if (target.source == MusicSearchSource.NETEASE) {
        scope.launch {
            enrichOnlineMetadata(context, playbackState, localMatch, target)
        }
    }
    playbackState.errorMsg = null
    // 类型须先于曲目状态记下，同为选曲播放
    playbackState.beginTrackSwitch(TrackSwitchKind.Select)
    playbackState.currentIndex = idx
    playbackState.currentTrack = playbackState.playlist[idx]
    playbackState.searchPanel.clearSearchResults()
    playTrackAt(context, playbackState, idx)
    // 本地文件直接起播，不等就绪回调
    playbackState.returnToPlayerRequested = true
    return true
}

// 代理优先，null 表示该音质不可用；非 http/https（含平台序列化出的 "null"）一律视为不可用
suspend fun resolvePlayUrlByQuality(
    sourceStore: com.yichao.evilgodxu.core.data.proxy.ProxySourceStore,
    target: NeteaseSongSearchResult,
    quality: MusicQuality,
): String? = withContext(Dispatchers.IO) {
    val url = ProxySourceEngine.resolveUrl(sourceStore, target, quality)
        ?: sourceStore.resolveLxUrl(target, quality)
        ?: when (target.source) {
        MusicSearchSource.NETEASE -> NeteaseMusicApi.songUrl(target.id, quality)
        MusicSearchSource.QQ -> QQMusicApi.songUrl(target.sourceId.orEmpty(), quality)
        MusicSearchSource.KUGOU -> KugouMusicApi.songUrl(target.sourceId.orEmpty())
        MusicSearchSource.KUWO -> KuwoMusicApi.songUrl(target.sourceId.orEmpty(), quality)
        else -> null
    }
    url?.takeIf { it.isHttpUrl() }
}

// 自适应解析：选定档→更高档→更低档，逐档取首个可用直链，全无则 null
private suspend fun resolveAdaptivePlayUrl(
    sourceStore: com.yichao.evilgodxu.core.data.proxy.ProxySourceStore,
    target: NeteaseSongSearchResult,
    candidates: List<MusicQuality>,
): ResolvedQualityPlayUrl? = candidates.firstPlayableUrl { candidate ->
    resolvePlayUrlByQuality(sourceStore, target, candidate)
}

// 按选定音质起播，标记待确认曲目供回调判成败；剩余档位留作播放失败后续试
suspend fun playSearchResultWithQuality(
    target: NeteaseSongSearchResult,
    quality: MusicQuality,
    playbackState: MusicPlaybackState,
    context: Context,
): Boolean {
    val resolved = resolveAdaptivePlayUrl(
        playbackState.proxySourceStore, target, quality.adaptiveCandidates(),
    ) ?: return false
    playbackState.pendingQualityPlayTrackId = target.playlistTrackId
    playbackState.searchPanel.qualityAttempt = OnlineQualityAttempt(target, resolved.remaining)
    playbackState.closeSearchResultsOnReady = true
    downloadAndPlay(context, playbackState, target, resolved.url)
    return true
}

// 试播失败后换档续试：解析剩余档位并重新起播，无可用档位返回 false 交回收尾
suspend fun retryQualityPlayback(playbackState: MusicPlaybackState): Boolean {
    val attempt = playbackState.searchPanel.qualityAttempt ?: return false
    val resolved = resolveAdaptivePlayUrl(
        playbackState.proxySourceStore, attempt.target, attempt.remaining,
    ) ?: return false
    playbackState.searchPanel.qualityAttempt = attempt.copy(remaining = resolved.remaining)
    playOnlineTrack(playbackState, attempt.target, resolved.url)
    // 歌词与封面已在首次尝试发起，换档只重下音频，但内嵌仍需沿用那份字节
    startOnlineCaching(
        playbackState.appContext,
        playbackState,
        attempt.target,
        resolved.url,
        playbackState.searchPanel.qualityCoverJob,
        playbackState.searchPanel.qualityLyricsJob,
    )
    return true
}
