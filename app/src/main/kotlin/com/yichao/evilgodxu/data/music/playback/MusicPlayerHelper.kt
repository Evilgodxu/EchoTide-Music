package com.yichao.evilgodxu.data.music.playback

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.yichao.evilgodxu.data.music.highlight.Highlight
import com.yichao.evilgodxu.data.music.highlight.HighlightStore
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.PlayMode
import com.yichao.evilgodxu.data.music.playback.core.TimelineRepeatMode
import com.yichao.evilgodxu.data.music.playback.engine.NativePlaybackEngine
import com.yichao.evilgodxu.service.MusicPlaybackService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 拉起播放服务并等它建好引擎；服务已就绪时直接复用 */
private suspend fun ensureEngine(context: Context, state: MusicPlaybackState): NativePlaybackEngine {
    state.nativeEngine?.let { return it }
    val deferred = state.engineReadyDeferred
        ?: CompletableDeferred<NativePlaybackEngine>().also { state.engineReadyDeferred = it }
    val engine = withContext(Dispatchers.Main) {
        ContextCompat.startForegroundService(context, Intent(context, MusicPlaybackService::class.java))
        withTimeoutOrNull(ENGINE_READY_TIMEOUT_MS) { deferred.await() }
    }
    if (engine == null) {
        if (state.engineReadyDeferred === deferred) state.engineReadyDeferred = null
        throw IllegalStateException("播放服务未就绪")
    }
    return engine
}

private const val ENGINE_READY_TIMEOUT_MS = 5_000L

/** 把播放模式落到自研引擎：循环方式；随机顺序已在时间线展开 */
internal fun applyPlaybackMode(engine: NativePlaybackEngine, mode: PlayMode) {
    engine.setCycleMode(repeatModeFor(mode))
}

private fun repeatModeFor(mode: PlayMode): TimelineRepeatMode = when (mode) {
    PlayMode.RepeatOne -> TimelineRepeatMode.ONE
    // 心动模式按列表循环，片段不是「播哪首」
    else -> TimelineRepeatMode.ALL
}

/**
 * 计算本次装载的时间线顺序（播放列表下标序列）。
 * 随机模式下顺序在进入时间线前展开：以本次起播曲为锚按固定随机环旋转，
 * 自然接续与手动下一首/上一首沿同一环走，不会每切一首重洗。
 */
private fun playOrderFor(state: MusicPlaybackState, tracks: List<MusicTrack>, anchorIndex: Int): List<Int> {
    if (state.playMode != PlayMode.Shuffle || tracks.isEmpty()) return tracks.indices.toList()
    val anchorId = tracks.getOrNull(anchorIndex)?.id ?: return tracks.indices.toList()
    val trackIds = tracks.map { it.id }
    val saved = state.shuffleOrderIds
    val orderIds = if (saved.size == trackIds.size && saved.contains(anchorId) && saved.toSet() == trackIds.toSet()) {
        saved
    } else {
        (listOf(anchorId) + trackIds.filter { it != anchorId }.shuffled()).also { state.shuffleOrderIds = it }
    }
    val cursor = orderIds.indexOf(anchorId)
    val rotated = orderIds.drop(cursor) + orderIds.take(cursor)
    val idToIndex = HashMap<Long, Int>(tracks.size)
    tracks.forEachIndexed { index, track -> idToIndex[track.id] = index }
    return rotated.mapNotNull { idToIndex[it] }
}

internal suspend fun playTrackAt(
    context: Context,
    state: MusicPlaybackState,
    index: Int,
    autoPlay: Boolean = true,
    clearQueue: Boolean = true,
    // 本次变更类型，界面据此决定过渡
    switchKind: TrackSwitchKind = TrackSwitchKind.Select,
) {
    state.playTrackMutex.withLock {
        // 手动切歌清空插队队列，自然接续由调用方关闭
        if (clearQueue) state.clearPlayNextQueue()
        val tracks = state.playlist
        val track = tracks.getOrNull(index) ?: return
        // 目标即当前曲时不记类型
        if (track.id != state.currentTrack?.id) {
            state.beginTrackSwitch(switchKind)
        }
        // 先确保服务就绪；准备队列期间服务可能被回收，进入主线程后再核对
        val engine = ensureEngine(context, state)
        // 起播前落定源位深与声道，避免轨道回调同步读头
        withContext(Dispatchers.IO) {
            state.recordSourceBitDepthBeforePlayback(track)
        }
        // 队列项由片段表推出，装载不含解析
        val playOrder = playOrderFor(state, tracks, index)
        val isIdentityOrder = playOrder.indices.all { playOrder[it] == it }
        val items = withContext(Dispatchers.IO) {
            if (isIdentityOrder) {
                state.cachedQueueItems ?: tracks.map { toQueueItem(it, clipFor(state, it)) }.also {
                    state.cachedQueueItems = it
                }
            } else {
                playOrder.map { tracks[it] }.map { toQueueItem(it, clipFor(state, it)) }
            }
        }
        val startTimelineIndex = playOrder.indexOf(index).coerceAtLeast(0)

        withContext(Dispatchers.Main) {
            // 准备期间服务可能被回收，重新拉起后再驱动
            val activeEngine = if (state.nativeEngine === engine) engine else ensureEngine(context, state)
            // 播放器已在目标曲上时沿用实际进度，避免从头重播
            val sameTrack = activeEngine.currentMediaId == track.id.toString()
            val sameQueue = queueItemsMatch(activeEngine, items)
            // 仅顺序变化（如进出随机播放）且当前条目未变：就地重排时间线，
            // 当前条目沿用已打开的解码与输出，不重开也不定位，避免音频短暂卡顿
            val pendingSaved = state.pendingSavedUri == track.audioUri
            val reorderInPlace = sameTrack && !sameQueue && !pendingSaved && canReorderQueueInPlace(
                loadedItems = activeEngine.loadedItems,
                loadedIndex = activeEngine.loadedIndex,
                items = items,
                targetIndex = startTimelineIndex,
            )
            val resumePosition = when {
                pendingSaved ->
                    mapSavedResumePosition(state.playMode, track, state.pendingResumePosition)
                sameTrack -> activeEngine.currentPositionMs().coerceAtLeast(0L)
                else -> 0L
            }
            // 以保存位置起播时记锚点，真实切歌不设；就地重排沿用现役进度
            state.resumeAnchorPosition = if (!reorderInPlace && resumePosition > 0L) resumePosition else -1L
            state.resumeAnchorTrackId = if (!reorderInPlace && resumePosition > 0L) track.id else -1L

            state.currentIndex = index
            state.currentTrack = track
            // 队列已接入播放器，待接入位置失效
            state.pendingQueueStartIndex = null
            state.errorMsg = null
            applyPlaybackMode(activeEngine, state.playMode)
            var playable = true
            if (reorderInPlace) {
                activeEngine.replaceEntries(items)
            } else if (!sameQueue) {
                playable = activeEngine.load(items, startTimelineIndex, resumePosition, repeatModeFor(state.playMode))
            } else if (!sameTrack) {
                activeEngine.select(startTimelineIndex)
                if (resumePosition > 0L) activeEngine.seekToMs(resumePosition)
            } else if (resumePosition > 0L && activeEngine.currentPositionMs() == 0L) {
                activeEngine.seekToMs(resumePosition)
            }
            // 装载/起播位置定位失败已由引擎回报错误，不再重复起播
            if (!playable) {
                activeEngine.pause()
            } else if (autoPlay) {
                activeEngine.setPlayWhenReady(true)
            } else {
                activeEngine.pause()
            }
            state.pendingSavedUri = null
            state.pendingResumePosition = 0L
        }
    }
}

private fun toQueueItem(track: MusicTrack, clip: Highlight? = null): PlaybackQueueItem =
    PlaybackQueueItem(
        mediaId = track.id.toString(),
        uri = track.audioUri,
        metadata = playbackMetadataFor(track),
        // 心动模式只在片段内播放，进度与时长随之裁剪
        clipStartMs = clip?.startMs ?: 0L,
        clipEndMs = clip?.endMs,
    )

// 队列项展示元数据，供系统媒体会话读取
private fun playbackMetadataFor(track: MusicTrack): PlaybackMetadata =
    PlaybackMetadata(
        title = track.title,
        artist = track.artist,
        albumTitle = track.albumName.takeIf { it.isNotBlank() },
        durationMs = track.duration.takeIf { it > 0 },
    )

/** 心动模式下该曲的片段，只查表不解析 */
private fun clipFor(state: MusicPlaybackState, track: MusicTrack): Highlight? =
    if (state.playMode == PlayMode.Highlight) HighlightStore.segmentOf(track.id) else null

/** 已扫描、有歌词且定位不出副歌才为真 */
internal fun isKnownHighlightMiss(track: MusicTrack): Boolean =
    HighlightStore.isKnownChorusMiss(track.id)

/** 把整曲绝对续播位置换算到当前片段坐标 */
private fun mapSavedResumePosition(mode: PlayMode, track: MusicTrack, savedAbsoluteMs: Long): Long {
    val saved = savedAbsoluteMs.coerceAtLeast(0L)
    if (mode != PlayMode.Highlight || saved <= 0L) return saved
    val clip = HighlightStore.segmentOf(track.id) ?: return saved
    if (saved !in clip.startMs until clip.endMs) return 0L
    return saved - clip.startMs
}

/** 切换心动模式后立即重建队列，含当前曲，两向都不跳 */
internal fun applyHighlightModeChange(context: Context, state: MusicPlaybackState) {
    val tracks = state.playlist
    // 队列项随模式变化，缓存作废
    state.cachedQueueItems = null
    if (tracks.isEmpty()) {
        state.nativeEngine?.let { applyPlaybackMode(it, state.playMode) }
        return
    }
    val enteringHighlight = state.playMode == PlayMode.Highlight
    state.playbackScope.launch {
        // 确保片段表已载入，否则会误判整库无片段
        HighlightStore.ensureLoaded(context)
        val items = withContext(Dispatchers.IO) {
            tracks.map { toQueueItem(it, if (enteringHighlight) HighlightStore.segmentOf(it.id) else null) }
        }
        // 构建期间模式又变了，结果作废
        if ((state.playMode == PlayMode.Highlight) != enteringHighlight) return@launch
        state.cachedQueueItems = items
        withContext(Dispatchers.Main) {
            val engine = state.nativeEngine ?: return@withContext
            // 装载前读取位置，装载后已是新坐标
            val absoluteBefore = currentClipStartMs(state) + engine.currentPositionMs().coerceAtLeast(0L)
            // 起播下标以引擎当前项为准
            val index = engine.currentMediaId?.toLongOrNull()
                ?.let { id -> tracks.indexOfFirst { it.id == id } }
                ?.takeIf { it in items.indices }
                ?: state.currentIndex.coerceIn(0, items.lastIndex)
            val wasPlaying = engine.isPlaying || engine.playWhenReady
            // 进入片段模式且有片段则从头听；否则沿用整曲位置
            val hasSegment = tracks.getOrNull(index)?.let { HighlightStore.segmentOf(it.id) } != null
            val target = if (enteringHighlight && hasSegment) 0L else absoluteBefore
            // 本次自带起播位置，清掉锚点
            state.resumeAnchorPosition = -1L
            state.resumeAnchorTrackId = -1L
            applyPlaybackMode(engine, state.playMode)
            // 队列未变则不重载，只摆正位置；定位失败由引擎回报错误，不再起播
            val ready = if (queueItemsMatch(engine, items)) {
                if (engine.currentPositionMs() != target) engine.seekToMs(target)
                true
            } else {
                engine.load(items, index, target, repeatModeFor(state.playMode))
            }
            if (ready) {
                if (wasPlaying) engine.setPlayWhenReady(true) else engine.pause()
            }
        }
        state.persistState()
    }
}

// 当前项片段起点，只由已装载项决定
private fun currentClipStartMs(state: MusicPlaybackState): Long {
    val engine = state.nativeEngine ?: return 0L
    val item = engine.loadedItems.getOrNull(engine.loadedIndex) ?: return 0L
    return item.clipStartMs.takeIf { it > 0L } ?: 0L
}

/** 条目身份：mediaId、来源与裁剪区间决定条目是否重开，元数据不参与 */
private data class QueueItemKey(
    val mediaId: String,
    val uri: String,
    val clipStartMs: Long,
    val clipEndMs: Long?,
)

private fun PlaybackQueueItem.queueKey(): QueueItemKey =
    QueueItemKey(mediaId, uri, clipStartMs, clipEndMs)

/** 队列逐项一致：须比 mediaId、URI 与裁剪区间 */
private fun queueItemsMatch(engine: NativePlaybackEngine, items: List<PlaybackQueueItem>): Boolean {
    val loadedItems = engine.loadedItems
    if (loadedItems.size != items.size) return false
    return items.indices.all { index -> loadedItems[index].queueKey() == items[index].queueKey() }
}

/**
 * 已装载队列与目标队列仅顺序不同、且当前条目身份未变：
 * 可经时间线替换就地重排，不重开当前条目。
 */
internal fun canReorderQueueInPlace(
    loadedItems: List<PlaybackQueueItem>,
    loadedIndex: Int,
    items: List<PlaybackQueueItem>,
    targetIndex: Int,
): Boolean {
    if (loadedItems.size != items.size) return false
    val current = loadedItems.getOrNull(loadedIndex) ?: return false
    val target = items.getOrNull(targetIndex) ?: return false
    if (current.queueKey() != target.queueKey()) return false
    return loadedItems.groupingBy { it.queueKey() }.eachCount() ==
        items.groupingBy { it.queueKey() }.eachCount()
}

/** 片段表更新后补到非当前项，避免打断播放；替换后作废缓存 */
internal fun applyNewClipsToLoadedQueue(state: MusicPlaybackState) {
    if (state.playMode != PlayMode.Highlight) return
    val engine = state.nativeEngine ?: return
    val tracks = state.playlist
    state.playbackScope.launch {
        withContext(Dispatchers.Main) {
            if (state.playMode != PlayMode.Highlight) return@withContext
            // 期间服务可能被回收，取当前引擎
            val activeEngine = state.nativeEngine ?: return@withContext
            val currentMediaId = activeEngine.currentMediaId
            var replaced = false
            val updated = activeEngine.loadedItems.map { loaded ->
                val track = tracks.firstOrNull { it.id.toString() == loaded.mediaId } ?: return@map loaded
                if (loaded.mediaId == currentMediaId) return@map loaded
                val desired = toQueueItem(track, HighlightStore.segmentOf(track.id))
                if (loaded.clipStartMs == desired.clipStartMs && loaded.clipEndMs == desired.clipEndMs) {
                    loaded
                } else {
                    replaced = true
                    desired
                }
            }
            if (replaced) {
                activeEngine.replaceEntries(updated)
                state.cachedQueueItems = null
            }
        }
    }
}

fun togglePlayPause(state: MusicPlaybackState) {
    state.playbackScope.launch {
        val engine = state.nativeEngine
        if (engine == null) {
            val context = state.appContext
            val index = state.currentIndex
            if (index >= 0) {
                // 恢复当前曲目而非切歌，保留插队队列
                playTrackAt(context, state, index, clearQueue = false)
            }
            return@launch
        }
        if (engine.isPlaying || engine.playWhenReady) engine.pause() else engine.setPlayWhenReady(true)
    }
}

/**
 * 定位并起播：seek、play 顺序执行。
 * 无引擎时定位改由装载起始位置完成。
 */
fun seekToAndPlay(state: MusicPlaybackState, positionMs: Long) {
    val engine = state.nativeEngine
    if (engine == null) {
        playTrackAtPosition(state, positionMs)
        return
    }
    // 作废歌词时间轴并复位回卷基准
    state.lyricTimeline.invalidate()
    state.progress.resetAfterSeek()
    state.playbackScope.launch {
        val activeEngine = state.nativeEngine ?: return@launch
        activeEngine.seekToMs(positionMs)
        activeEngine.setPlayWhenReady(true)
    }
}

/** 无引擎时按指定位置装载，锚点用整曲时间 */
private fun playTrackAtPosition(state: MusicPlaybackState, positionMs: Long) {
    val context = state.appContext
    val index = state.currentIndex
    val track = state.playlist.getOrNull(index) ?: return
    state.pendingSavedUri = track.audioUri
    state.pendingResumePosition = positionMs
    state.playbackScope.launch { playTrackAt(context, state, index, clearQueue = false) }
}

/** 就地替换队列中该曲的项，不重建时间线；返回是否已无旧项 */
internal suspend fun replaceLoadedTrackSource(state: MusicPlaybackState, track: MusicTrack): Boolean =
    withContext(Dispatchers.Main) {
        val engine = state.nativeEngine ?: return@withContext true
        var currentStillOld = false
        var changed = false
        val updated = engine.loadedItems.map { loaded ->
            if (loaded.mediaId != track.id.toString()) return@map loaded
            if (loaded.mediaId == engine.currentMediaId) {
                // 当前项由调用方按进度换源，这里不动
                currentStillOld = true
                return@map loaded
            }
            changed = true
            toQueueItem(track, clipFor(state, track))
        }
        if (changed) {
            engine.replaceEntries(updated)
            state.cachedQueueItems = null
        }
        !currentStillOld
    }

/** 元数据变更后刷新队列同名项，只换元数据不重建 */
internal suspend fun refreshLoadedTrackMetadata(state: MusicPlaybackState, track: MusicTrack) =
    withContext(Dispatchers.Main) {
        val engine = state.nativeEngine ?: return@withContext
        val metadata = playbackMetadataFor(track)
        var changed = false
        val updated = engine.loadedItems.map { loaded ->
            if (loaded.mediaId != track.id.toString()) return@map loaded
            if (loaded.metadata == metadata) return@map loaded
            changed = true
            loaded.copy(metadata = metadata)
        }
        if (changed) {
            engine.replaceEntries(updated)
            state.cachedQueueItems = null
        }
    }

/** 当前项就地换成新无损文件并按原进度续播；返回是否生效 */
suspend fun swapCurrentSourceToUri(state: MusicPlaybackState, index: Int, positionMs: Long): Boolean =
    withContext(Dispatchers.Main) {
        val engine = state.nativeEngine ?: return@withContext false
        val track = state.playlist.getOrNull(index) ?: return@withContext false
        val playerIndex = engine.loadedIndex
        if (playerIndex < 0) return@withContext false
        val current = engine.loadedItems.getOrNull(playerIndex) ?: return@withContext false
        // 播放器已离开目标曲，替换会落错项
        if (engine.currentMediaId != track.id.toString()) return@withContext false
        val newItem = toQueueItem(track, clipFor(state, track))
        if (current.uri == newItem.uri) {
            return@withContext false
        }
        // 保持播放意图
        val wasPlaying = engine.isPlaying || engine.playWhenReady
        val resumePosition = positionMs.coerceAtLeast(0L)
        // 记锚点防进度清 0 再回填
        state.resumeAnchorPosition = if (resumePosition > 0L) resumePosition else -1L
        state.resumeAnchorTrackId = if (resumePosition > 0L) track.id else -1L
        // 在播放作用域执行，调用方取消不中断
        state.playbackScope.launch {
            val updated = engine.loadedItems.toMutableList()
            if (playerIndex in updated.indices) updated[playerIndex] = newItem
            engine.replaceEntries(updated)
            if (resumePosition > 0L) engine.seekToMs(resumePosition)
            if (wasPlaying) engine.setPlayWhenReady(true) else engine.pause()
        }.join()
        true
    }