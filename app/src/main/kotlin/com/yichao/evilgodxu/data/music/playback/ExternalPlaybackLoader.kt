package com.yichao.evilgodxu.data.music.playback

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.net.toUri
import com.yichao.evilgodxu.data.music.MusicScanner
import com.yichao.evilgodxu.data.music.PlaylistRefresher
import com.yichao.evilgodxu.data.music.download.cacheOpenedAudioToDownloads
import com.yichao.evilgodxu.data.music.download.registerCachedFileAsLocal
import com.yichao.evilgodxu.data.music.download.resolveAudioExtension
import com.yichao.evilgodxu.data.music.metadata.MetadataEnricher
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.normalizedAudioUri
import com.yichao.evilgodxu.data.music.panel.normalizeTitle
import com.yichao.evilgodxu.data.music.resolveLocalPath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 外部音频装载：先补齐会话，再并入歌单并起播。
 * 曲库变更监听在此登记。
 */
class ExternalPlaybackLoader(
    private val context: Context,
    private val playbackState: MusicPlaybackState,
    private val playlistRefresher: PlaylistRefresher,
    private val metadataEnricher: MetadataEnricher,
) {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private var initialization: Deferred<Unit>? = null
    private val externalTrackMutex = Mutex()
    private var pendingExternalUri: Uri? = null
    private var mediaObserverRegistered = false
    private var refreshJob: Job? = null
    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            // 系统扫描回调密集，合并为一次延迟刷新
            refreshJob?.cancel()
            refreshJob = scope.launch {
                delay(MEDIA_REFRESH_DEBOUNCE_MS)
                refreshPlaylist()
            }
        }
    }

    /** 播放外部音频；重复调用以最后一次为准。调用前须已授予全部文件访问 */
    fun play(uri: Uri) {
        pendingExternalUri = uri
        prepare()
        scope.launch {
            externalTrackMutex.withLock {
                initialization?.await()
                if (pendingExternalUri != uri) return@withLock
                val source = MusicScanner.fromUri(context, uri) ?: return@withLock
                val extension = resolveAudioExtension(context, uri)
                // 复制前先查曲库：同名同格式（含扩展名）已有条目直接播已有的，不重复落盘
                val libraryTrack = withContext(Dispatchers.Main) {
                    playbackState.defaultPlaylist.firstOrNull {
                        musicTrackMatchesSource(it, source.title, source.artist, extension)
                    } ?: playbackState.playlist.firstOrNull {
                        musicTrackMatchesSource(it, source.title, source.artist, extension)
                    }
                }
                // 曲库没有才与在线缓存共用目录与命名落盘：同名已存在直接复用
                val cached = if (libraryTrack == null) {
                    cacheOpenedAudioToDownloads(context, uri, source.title, source.artist, extension)
                        ?: return@withLock
                } else {
                    null
                }
                val track = libraryTrack ?: MusicScanner.fromUri(context, cached!!.audioUri.toUri()) ?: return@withLock
                val targetUri = track.audioUri.toUri().normalizeScheme()
                // 落盘副本保留空 path：曲库未收录（不足 30 秒等）时仍作为外部条目留在歌单，收录后由路径迁移
                val targetPath = cached?.path ?: track.path.takeIf { it.isNotBlank() }
                    ?: resolveLocalPath(context, targetUri.toString())
                val targetIndex = withContext(Dispatchers.Main) {
                    val existingIndex = playbackState.playlist.indexOfFirst {
                        isSameAudioTrack(it, targetUri, targetPath)
                    }
                    if (existingIndex >= 0) {
                        existingIndex
                    } else {
                        playbackState.playlist =
                            deduplicateTracks(playbackState.playlist + track)
                        playbackState.playlist.indexOfFirst {
                            isSameAudioTrack(it, targetUri, targetPath)
                        }
                    }
                }
                if (targetIndex < 0) return@withLock
                playbackState.persistPlaylist()
                withContext(Dispatchers.Main) {
                    // 类型须与曲目写入同帧，playTrackAt 不再补记
                    playbackState.beginTrackSwitch(TrackSwitchKind.Select)
                    playbackState.currentIndex = targetIndex
                    playbackState.currentTrack = playbackState.playlist[targetIndex]
                }
                withContext(Dispatchers.Main) {
                    playTrackAt(context, playbackState, targetIndex)
                }
                // 新复制的缓存副本并入曲库，当前项迁到本地条目，与在线缓存落定后一致
                if (cached != null) {
                    val activeId = withContext(Dispatchers.Main) { playbackState.currentTrack?.id } ?: track.id
                    registerCachedFileAsLocal(context, playbackState, activeId, cached.audioUri, playlistRefresher)
                }
                pendingExternalUri = null
            }
        }
    }

    // 释放：停后台任务并摘掉曲库监听
    fun release() {
        refreshJob?.cancel()
        if (mediaObserverRegistered) {
            context.contentResolver.unregisterContentObserver(mediaObserver)
            mediaObserverRegistered = false
        }
        scope.cancel()
    }

    // 预热会话；重复调用无副作用
    private fun prepare() {
        if (initialization != null) return
        initialization = scope.async {
            playbackState.restoreSavedState(context)
            // MediaController 仅限主线程访问
            val playerActive = withContext(Dispatchers.Main) { playbackState.isPlayerActive }
            if (!playerActive) {
                playbackState.removeUnavailableExternalTracks(context)
            }
            if (playbackState.playlist.isEmpty()) {
                scanAndPlay()
            } else {
                withContext(Dispatchers.Main) {
                    restoreCurrentTrack()
                    // 预读歌词，迷你播放器可即显
                    playbackState.requestMetadata(playbackState.currentTrack)
                }
                // 全量补全延迟，避免抢占起播解码 IO
                scope.launch {
                    delay(METADATA_ENRICH_DELAY_MS)
                    metadataEnricher.enrichAndCleanup(context, playbackState)
                }
            }
            withContext(Dispatchers.Main) {
                playbackState.syncPlaybackState()
                playbackState.progress.updatePosition()
            }
            registerMediaObserver()
        }
    }

    private suspend fun scanAndPlay() {
        playlistRefresher.refresh(context, playbackState, restoreCurrent = true) {
            scope.launch { metadataEnricher.enrichAndCleanup(context, playbackState) }
        }
    }

    private suspend fun refreshPlaylist() {
        playlistRefresher.refresh(context, playbackState, restoreCurrent = false) {
            scope.launch { metadataEnricher.enrichAndCleanup(context, playbackState) }
        }
    }

    private fun registerMediaObserver() {
        if (mediaObserverRegistered) return
        context.contentResolver.registerContentObserver(
            android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            true,
            mediaObserver
        )
        mediaObserverRegistered = true
    }

    private fun restoreCurrentTrack() {
        if (playbackState.playlist.isEmpty() || playbackState.currentTrack != null) return
        val savedUri = playbackState.pendingSavedUri
        val index = savedUri?.let { uri -> playbackState.playlist.indexOfFirst { it.audioUri == uri } }
            ?.takeIf { it >= 0 }
            ?: 0
        playbackState.currentIndex = index
        playbackState.currentTrack = playbackState.playlist[index]
    }

    private fun deduplicateTracks(tracks: List<MusicTrack>): List<MusicTrack> =
        tracks.distinctBy { normalizedAudioUri(it.audioUri) }

    private fun isSameAudioTrack(track: MusicTrack, targetUri: Uri, targetPath: String?): Boolean =
        normalizedAudioUri(track.audioUri) == normalizedAudioUri(targetUri.toString()) ||
            (targetPath != null && track.path.isNotBlank() && track.path == targetPath)

    private companion object {
        // 曲库变更去抖：系统扫描时回调密集
        const val MEDIA_REFRESH_DEBOUNCE_MS = 300L
        // 全量补全延迟，先让外部音频起播
        const val METADATA_ENRICH_DELAY_MS = 3_000L
    }
}

// 曲库匹配键：归一化标题 + 归一化艺术家 + 文件扩展名；同名不同格式视为不同曲目
internal fun musicTrackMatchesSource(
    track: MusicTrack,
    title: String,
    artist: String,
    extension: String,
): Boolean {
    if (track.isOnlinePlay) return false
    val source = track.path.ifBlank { track.audioUri }
    return normalizeTitle(track.title) == normalizeTitle(title) &&
        normalizeTitle(track.artist) == normalizeTitle(artist) &&
        trackAudioExtension(source) == extension
}

// 从路径或 URI 取音频扩展名，忽略查询串
internal fun trackAudioExtension(source: String): String =
    source.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()