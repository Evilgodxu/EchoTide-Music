package com.yichao.evilgodxu.syncplayback

import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.asImageBitmap
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.data.music.PlaylistRefresher
import com.yichao.evilgodxu.data.music.api.fetchPlatformLyrics
import com.yichao.evilgodxu.data.music.download.SyncCachedAudio
import com.yichao.evilgodxu.data.music.download.cacheOnlineAudioForSync
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataCache
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.model.playlistTrackId
import com.yichao.evilgodxu.data.music.playback.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.engine.EnginePlaybackState
import com.yichao.evilgodxu.data.music.playback.playTrackAt
import com.yichao.evilgodxu.data.music.proxy.ProxySourceEngine
import com.yichao.evilgodxu.data.music.proxy.ProxySourceStore
import com.yichao.evilgodxu.data.repository.SettingsRepository
import com.yichao.evilgodxu.log.CrashLogManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 同步播放控制器（应用级单例）：
 * 跟随外部媒体会话 → 本地曲库/在线搜索匹配并缓存 → 暂停源 App 并接管到本应用播放。
 * 状态变更与系统媒体操作都在主线程串行执行。
 */
class SyncPlaybackController(
    private val context: Context,
    private val playbackState: MusicPlaybackState,
    private val settingsRepository: SettingsRepository,
    private val playlistRefresher: PlaylistRefresher,
    private val proxySourceStore: ProxySourceStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val tracker = ExternalMediaSessionTracker(context)
    private val machine = SyncPlaybackMachine()
    private val _uiState = MutableStateFlow(SyncPlaybackUiState())
    val uiState: StateFlow<SyncPlaybackUiState> = _uiState.asStateFlow()

    private var externalSnapshot: ExternalSessionSnapshot? = null
    private var externalCoverKey: String? = null
    private var externalCover: androidx.compose.ui.graphics.ImageBitmap? = null

    private var matchJob: Job? = null
    private var matchToken = 0
    private var matchSourceKey: String? = null
    private var matchSourceWasPlaying = false
    // 本应用已为本次匹配装载好（暂停态）播放，接管完成或取消前需据此释放
    private var ownPreparedForMatch = false
    // 接管尾声由我们暂停了源 App，用于关闭开关/取消时恢复
    private var sourcePausedByUs = false
    private var tickerJob: Job? = null

    init {
        scope.launch {
            settingsRepository.playbackSettings
                .map { it.syncPlaybackEnabled }
                .distinctUntilChanged()
                .collect(::onEnabledChanged)
        }
        // 接管后本应用播放出错：释放自己的播放、恢复源 App 并回到跟随
        scope.launch {
            snapshotFlow { playbackState.errorMsg }.collect { message ->
                if (message != null && machine.phase == SyncPlaybackPhase.TAKEN_OVER) {
                    handleTakeoverPlaybackError()
                }
            }
        }
        playbackState.onAudioFocusLost = {
            scope.launch { handleOwnPlaybackFocusLost() }
        }
    }

    // ---- 悬浮播放器交互 ----

    fun onSyncButtonClick() {
        when (machine.phase) {
            SyncPlaybackPhase.FOLLOWING -> beginTakeover()
            SyncPlaybackPhase.TAKEN_OVER -> exitTakeoverByUser()
            else -> Unit
        }
    }

    fun toggleExternalPlayPause() {
        if (!machine.enabled) return
        if (machine.phase == SyncPlaybackPhase.FOLLOWING || machine.phase == SyncPlaybackPhase.MATCHING) {
            tracker.togglePlayPause()
        }
    }

    fun skipExternalNext() {
        if (machine.enabled && machine.phase != SyncPlaybackPhase.TAKEN_OVER) tracker.skipNext()
    }

    fun skipExternalPrevious() {
        if (machine.enabled && machine.phase != SyncPlaybackPhase.TAKEN_OVER) tracker.skipPrevious()
    }

    fun seekExternal(positionMs: Long) {
        if (!machine.enabled || machine.phase == SyncPlaybackPhase.TAKEN_OVER) return
        val snapshot = externalSnapshot ?: return
        if (!snapshot.canSeek) return
        tracker.seekTo(clampPosition(positionMs, snapshot.durationMs))
    }

    // ---- 开关 ----

    private fun onEnabledChanged(enabled: Boolean) {
        if (enabled == machine.enabled) return
        if (!enabled) {
            teardownSync()
            return
        }
        machine.setEnabled(true)
        sourcePausedByUs = false
        // 跟随期间本应用不发声、不占焦点；若此前正在播放，先释放
        if (playbackState.isPlayerActive) {
            playbackState.softRelease()
        }
        tracker.start(::onExternalSnapshot)
        startTicker()
        publishState()
    }

    private fun teardownSync() {
        val phase = machine.phase
        matchToken++
        matchJob?.cancel()
        matchJob = null
        val resumeSource = sourcePausedByUs && phase != SyncPlaybackPhase.TAKEN_OVER
        sourcePausedByUs = false
        ownPreparedForMatch = false
        // 先释放自己的播放与焦点，再把播放权还给源 App
        if (phase == SyncPlaybackPhase.TAKEN_OVER || phase == SyncPlaybackPhase.MATCHING || playbackState.nativeEngine != null) {
            stopOwnSyncedPlayback(clearError = true)
        }
        if (resumeSource) tracker.play()
        tickerJob?.cancel()
        tickerJob = null
        tracker.stop()
        externalSnapshot = null
        externalCoverKey = null
        externalCover = null
        machine.setEnabled(false)
        publishState()
    }

    // ---- 外部会话 ----

    private fun onExternalSnapshot(snapshot: ExternalSessionSnapshot?) {
        externalSnapshot = snapshot
        updateExternalCover(snapshot)
        val effects = machine.onExternalChanged(snapshot?.source)
        for (effect in effects) {
            when (effect) {
                SyncMachineEffect.CancelMatching -> cancelMatching()
                SyncMachineEffect.ExitTakeover -> handleExternalForcedExit()
            }
        }
        publishState()
    }

    private fun updateExternalCover(snapshot: ExternalSessionSnapshot?) {
        if (snapshot == null) {
            externalCover = null
            externalCoverKey = null
            return
        }
        val key = snapshot.source.trackKey
        if (key != externalCoverKey) {
            externalCoverKey = key
            externalCover = snapshot.cover?.let { it.asImageBitmap() }
        } else if (externalCover == null && snapshot.cover != null) {
            externalCover = snapshot.cover.asImageBitmap()
        }
    }

    private fun cancelMatching() {
        matchToken++
        matchJob?.cancel()
        matchJob = null
        if (ownPreparedForMatch || playbackState.nativeEngine != null) {
            stopOwnSyncedPlayback(clearError = true)
        }
        ownPreparedForMatch = false
        sourcePausedByUs = false
    }

    private fun handleExternalForcedExit() {
        // 外部切歌/重新播放：释放本应用播放与焦点，跟随最新外部会话
        stopOwnSyncedPlayback(clearError = true)
        publishState()
    }

    private fun handleOwnPlaybackFocusLost() {
        if (machine.phase != SyncPlaybackPhase.TAKEN_OVER) return
        stopOwnSyncedPlayback()
        machine.exitTakeover(externalSnapshot != null)
        publishState()
    }

    private fun handleTakeoverPlaybackError() {
        if (machine.phase != SyncPlaybackPhase.TAKEN_OVER) return
        val ownPosition = currentOwnPositionMs()
        stopOwnSyncedPlayback(clearError = true)
        if (externalSnapshot?.canSeek == true) tracker.seekTo(ownPosition)
        tracker.play()
        machine.exitTakeover(externalSnapshot != null)
        publishState()
        showToast(R.string.sync_playback_playback_failed)
    }

    private fun exitTakeoverByUser() {
        if (machine.phase != SyncPlaybackPhase.TAKEN_OVER) return
        val ownPosition = currentOwnPositionMs()
        stopOwnSyncedPlayback(clearError = true)
        if (externalSnapshot?.canSeek == true) tracker.seekTo(ownPosition)
        machine.exitTakeover(externalSnapshot != null)
        publishState()
    }

    // ---- 接管流程 ----

    private fun beginTakeover() {
        val snapshot = externalSnapshot ?: return
        val query = buildSyncMatchQuery(snapshot.title, snapshot.artist, snapshot.durationMs)
        if (!query.isUsable) {
            showToast(R.string.sync_playback_search_failed)
            return
        }
        if (!machine.beginMatching(snapshot.source.trackKey, snapshot.source.isPlaying)) return
        val token = ++matchToken
        matchJob?.cancel()
        matchSourceKey = snapshot.source.trackKey
        matchSourceWasPlaying = snapshot.source.isPlaying
        sourcePausedByUs = false
        // 主线程先取一份曲库与搜索源快照，匹配过程不反复读 Compose 状态
        val library = playbackState.libraryTracks
        val preferredSource = playbackState.searchSource
        publishState()
        matchJob = scope.launch {
            executeTakeover(token, query, library, preferredSource)
        }
    }

    private fun isTokenActive(token: Int): Boolean =
        token == matchToken && machine.phase == SyncPlaybackPhase.MATCHING

    private suspend fun executeTakeover(
        token: Int,
        query: SyncMatchQuery,
        library: List<MusicTrack>,
        preferredSource: MusicSearchSource,
    ) {
        try {
            val local = withContext(Dispatchers.Default) { matchLocalTrack(library, query) }
            if (!isTokenActive(token)) return
            var onlineResult: NeteaseSongSearchResult? = null
            val track = if (local != null) {
                local
            } else {
                val online = searchOnlineSyncMatch(proxySourceStore, preferredSource, query)
                if (!isTokenActive(token)) return
                if (online == null) {
                    failMatch(token, R.string.sync_playback_search_failed)
                    return
                }
                onlineResult = online
                val url = resolveSyncPlayUrl(proxySourceStore, online)
                if (!isTokenActive(token)) return
                if (url == null) {
                    failMatch(token, R.string.sync_playback_search_failed)
                    return
                }
                val cached = cacheOnlineAudioForSync(context, proxySourceStore, online, url)
                if (!isTokenActive(token)) return
                if (cached == null) {
                    failMatch(token, R.string.sync_playback_cache_failed)
                    return
                }
                integrateCachedTrack(token, cached, online) ?: return
            }
            if (!isTokenActive(token)) return
            // 1. 后台装载到暂停态，不打断源 App、不抢焦点
            val prepared = prepareOwnPlayback(track, currentExternalPositionMs())
            if (!isTokenActive(token)) {
                // 准备期间匹配已取消：无论准备结果如何都不留半装载状态
                stopOwnSyncedPlayback(clearError = true)
                return
            }
            if (!prepared) {
                failMatch(token, R.string.sync_playback_prepare_failed)
                return
            }
            ownPreparedForMatch = true
            // 接管后沿用在线播放的取词链路：代理优先、平台兜底，后台补歌词不阻塞接管
            onlineResult?.let { startSyncLyricsFetch(track.id, it) }
            // 2. 准备完成后再核对一次外部状态，仍有效才进入唯一会暂停源 App 的尾声
            if (!externalStillEligible()) {
                cancelMatching()
                publishState()
                return
            }
            val latest = externalSnapshot ?: run {
                cancelMatching()
                publishState()
                return
            }
            val takeoverPosition = clampPosition(
                latest.source.positionAt(SystemClock.elapsedRealtime()),
                latest.durationMs,
            )
            val engine = playbackState.nativeEngine
            if (engine == null || engine.currentMediaId != track.id.toString() ||
                !engine.seekToMs(takeoverPosition)
            ) {
                failMatch(token, R.string.sync_playback_prepare_failed)
                return
            }
            if (!isTokenActive(token)) {
                stopOwnSyncedPlayback(clearError = true)
                ownPreparedForMatch = false
                return
            }
            // 3. 暂停源 App → 请求焦点起播本应用，从源 App 当前进度续播
            sourcePausedByUs = true
            machine.markSourcePausedByUs()
            tracker.pause()
            engine.setPlayWhenReady(true)
            val started = awaitOwnPlaybackStarted(token, track.id)
            if (started && isTokenActive(token)) {
                ownPreparedForMatch = false
                sourcePausedByUs = false
                if (!machine.completeMatching()) {
                    stopOwnSyncedPlayback(clearError = true)
                    publishState()
                    return
                }
                publishState()
                return
            }
            ownPreparedForMatch = false
            if (isTokenActive(token)) {
                // 起播失败：释放本应用、恢复源 App、提示并继续跟随
                sourcePausedByUs = false
                stopOwnSyncedPlayback(clearError = true)
                tracker.play()
                machine.failMatching(externalSnapshot != null)
                publishState()
                showToast(R.string.sync_playback_playback_failed)
            } else {
                // 起播瞬间外部状态已变化，跟随最新即可
                sourcePausedByUs = false
                stopOwnSyncedPlayback(clearError = true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            if (isTokenActive(token)) {
                CrashLogManager.logException("SyncPlayback", "同步播放接管失败", e)
                failMatch(token, R.string.sync_playback_prepare_failed)
            }
        }
    }

    private fun externalStillEligible(): Boolean {
        val latest = externalSnapshot ?: return false
        if (latest.source.trackKey != matchSourceKey) return false
        if (matchSourceWasPlaying && !latest.source.isPlaying) return false
        return true
    }

    private fun failMatch(token: Int, @StringRes messageRes: Int) {
        if (!isTokenActive(token)) return
        ownPreparedForMatch = false
        sourcePausedByUs = false
        if (playbackState.nativeEngine != null) {
            stopOwnSyncedPlayback(clearError = true)
        }
        machine.failMatching(externalSnapshot != null)
        publishState()
        showToast(messageRes)
    }

    private suspend fun integrateCachedTrack(
        token: Int,
        cached: SyncCachedAudio,
        result: NeteaseSongSearchResult,
    ): MusicTrack? {
        try {
            withContext(Dispatchers.IO) {
                playlistRefresher.refresh(context, playbackState, restoreCurrent = true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            CrashLogManager.logException("SyncPlayback", "刷新曲库失败", e)
        }
        if (!isTokenActive(token)) return null
        val path = cached.path
        fun matches(track: MusicTrack): Boolean =
            (!path.isNullOrBlank() && track.path == path) || track.audioUri == cached.audioUri
        playbackState.libraryTracks.firstOrNull(::matches)?.let { return it }
        playbackState.playlist.firstOrNull(::matches)?.let { return it }
        return MusicTrack(
            id = cached.mediaId ?: result.playlistTrackId,
            path = path.orEmpty(),
            audioUri = cached.audioUri,
            title = result.title,
            artist = result.artist,
            duration = result.duration,
            albumId = 0L,
            albumName = result.album.orEmpty(),
            neteaseId = if (result.source == MusicSearchSource.NETEASE) result.id else 0L,
            neteaseCoverUrl = result.coverUrl.orEmpty(),
            isOnlinePlay = path.isNullOrBlank(),
        )
    }

    // 与在线搜索起播一致：代理歌词优先，平台内置歌词兜底，回写内存曲目与歌词缓存
    private fun startSyncLyricsFetch(trackId: Long, result: NeteaseSongSearchResult) {
        val current = playbackState.playlist.firstOrNull { it.id == trackId }
        if (current != null && current.lyricLines.isNotEmpty()) return
        scope.launch {
            try {
                val lines = withContext(Dispatchers.IO) {
                    ProxySourceEngine.lyricLines(proxySourceStore, result)
                        ?: fetchPlatformLyrics(result)
                }
                if (lines.isEmpty()) return@launch
                val lyricPath = withContext(Dispatchers.IO) {
                    MusicMetadataCache.saveLyrics(context, result.title, result.artist, lines).orEmpty()
                }
                withContext(Dispatchers.Main) {
                    val track = playbackState.playlist.firstOrNull { it.id == trackId } ?: return@withContext
                    if (track.lyricLines.isEmpty()) {
                        playbackState.updateTrack(
                            track.copy(
                                lyricCachePath = lyricPath,
                                lyricLines = lines,
                                lyricFailed = false,
                            )
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                CrashLogManager.logException("SyncPlayback", "获取同步播放歌词失败: ${result.title}", e)
            }
        }
    }

    private fun ensureTrackInQueue(track: MusicTrack): Int {
        playbackState.playlist.indexOfFirst { it.id == track.id || it.audioUri == track.audioUri }
            .takeIf { it >= 0 }
            ?.let { return it }
        val appended = playbackState.playlist + track
        playbackState.playlist = appended
        if (playbackState.defaultPlaylist.none { it.id == track.id || it.audioUri == track.audioUri }) {
            playbackState.defaultPlaylist = playbackState.defaultPlaylist + track
        }
        playbackState.persistPlaylist()
        return appended.lastIndex
    }

    private suspend fun prepareOwnPlayback(track: MusicTrack, startPositionMs: Long): Boolean {
        val index = ensureTrackInQueue(track)
        playTrackAt(context, playbackState, index, autoPlay = false, clearQueue = false)
        val engine = playbackState.nativeEngine ?: return false
        if (playbackState.errorMsg != null) return false
        if (engine.currentMediaId != track.id.toString()) return false
        // 暂停态定位会打开解码器，同时校验曲目可解码；失败即判定准备失败
        val target = clampPosition(startPositionMs, track.duration)
        return engine.seekToMs(target)
    }

    private suspend fun awaitOwnPlaybackStarted(token: Int, trackId: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + START_TIMEOUT_MS
        var sawPlayIntent = false
        while (SystemClock.elapsedRealtime() < deadline) {
            val engine = playbackState.nativeEngine
            if (playbackState.errorMsg != null) return false
            if (engine == null || engine.currentMediaId != trackId.toString()) {
                if (!isTokenActive(token)) return false
                delay(START_POLL_MS)
                continue
            }
            if (engine.isPlaying && engine.playbackState == EnginePlaybackState.READY) return true
            if (engine.playWhenReady) {
                sawPlayIntent = true
            } else if (sawPlayIntent) {
                // 焦点申请失败或被系统暂停，服务会把 playWhenReady 收回
                return false
            }
            delay(START_POLL_MS)
        }
        return false
    }

    private fun stopOwnSyncedPlayback(clearError: Boolean = false) {
        playbackState.softRelease()
        if (clearError) playbackState.errorMsg = null
    }

    // ---- 状态发布 ----

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                delay(POSITION_TICK_MS)
                val snapshot = externalSnapshot ?: continue
                if (machine.phase == SyncPlaybackPhase.TAKEN_OVER) continue
                if (snapshot.source.isPlaying && snapshot.source.playbackSpeed > 0f) {
                    publishState()
                }
            }
        }
    }

    private fun publishState() {
        val enabled = machine.enabled
        val phase = if (enabled) machine.phase else SyncPlaybackPhase.WAITING
        val external = if (enabled) externalSnapshot?.let(::toExternalUi) else null
        _uiState.value = SyncPlaybackUiState(enabled = enabled, phase = phase, external = external)
    }

    private fun toExternalUi(snapshot: ExternalSessionSnapshot): SyncExternalTrackUi =
        SyncExternalTrackUi(
            trackKey = snapshot.source.trackKey,
            title = snapshot.title,
            artist = snapshot.artist,
            cover = externalCover,
            durationMs = snapshot.durationMs,
            isPlaying = snapshot.source.isPlaying,
            positionMs = clampPosition(
                snapshot.source.positionAt(SystemClock.elapsedRealtime()),
                snapshot.durationMs,
            ),
            canSeek = snapshot.canSeek,
            canSkipNext = snapshot.canSkipNext,
            canSkipPrevious = snapshot.canSkipPrevious,
            canTogglePlay = snapshot.canTogglePlay,
            lyricLine = snapshot.lyricLine,
        )

    private fun currentExternalPositionMs(): Long {
        val snapshot = externalSnapshot ?: return 0L
        return clampPosition(
            snapshot.source.positionAt(SystemClock.elapsedRealtime()),
            snapshot.durationMs,
        )
    }

    private fun currentOwnPositionMs(): Long {
        val engine = playbackState.nativeEngine
        val enginePosition = engine?.currentPositionMs()?.coerceAtLeast(0L) ?: 0L
        return if (enginePosition > 0L) enginePosition else playbackState.currentPosition.coerceAtLeast(0L)
    }

    private fun clampPosition(positionMs: Long, durationMs: Long): Long {
        val nonNegative = positionMs.coerceAtLeast(0L)
        return if (durationMs > 0L) nonNegative.coerceAtMost(durationMs) else nonNegative
    }

    private fun showToast(@StringRes messageRes: Int) {
        Toast.makeText(context.applicationContext, context.getString(messageRes), Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val POSITION_TICK_MS = 250L
        const val START_TIMEOUT_MS = 5_000L
        const val START_POLL_MS = 40L
    }
}