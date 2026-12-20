package com.yichao.evilgodxu.syncplayback

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.yichao.evilgodxu.log.CrashLogManager
import com.yichao.evilgodxu.permission.hasNotificationListenerAccess

// 外部会话快照：模型层判断状态机，其余字段给悬浮播放器展示
internal data class ExternalSessionSnapshot(
    val source: SyncSourceSnapshot,
    val packageName: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val canSeek: Boolean,
    val canSkipNext: Boolean,
    val canSkipPrevious: Boolean,
    val canTogglePlay: Boolean,
    val cover: Bitmap?,
    val lyricLine: String? = null,
)

/**
 * 通过通知使用权读取其他应用的活跃媒体会话，并把控制命令转发给当前跟随的会话。
 * 自身包名的会话被排除，避免跟随到本应用。
 */
internal class ExternalMediaSessionTracker(private val context: Context) {

    private val handler = Handler(Looper.getMainLooper())
    private val sessionManager: MediaSessionManager? =
        context.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(context, SyncNotificationListenerService::class.java)

    private var listener: ((ExternalSessionSnapshot?) -> Unit)? = null
    private var started = false
    private var controllers: List<MediaController> = emptyList()
    private var callbackControllers: Map<MediaController, MediaController.Callback> = emptyMap()
    private var activeController: MediaController? = null
    private var lastTrackKey: String? = null
    private var lastCover: Bitmap? = null
    private val lyricResolver = ExternalLyricResolver()
    private val sessionLyrics = HashMap<String, String>()
    private val notificationLyricListener: () -> Unit = {
        handler.post { if (started) publish() }
    }

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { list ->
            updateControllers(list.orEmpty())
            publish()
        }

    fun start(listener: (ExternalSessionSnapshot?) -> Unit) {
        this.listener = listener
        if (started) {
            listener(currentSnapshot())
            return
        }
        started = true
        ExternalNotificationStore.addListener(notificationLyricListener)
        val manager = sessionManager
        if (manager == null || !hasNotificationListenerAccess(context)) {
            listener(null)
            return
        }
        try {
            manager.addOnActiveSessionsChangedListener(sessionsChangedListener, listenerComponent, handler)
            updateControllers(manager.getActiveSessions(listenerComponent))
        } catch (e: SecurityException) {
            CrashLogManager.logException("SyncSessionTracker", "读取外部媒体会话失败（通知使用权不可用）", e)
            updateControllers(emptyList())
        } catch (e: Exception) {
            CrashLogManager.logException("SyncSessionTracker", "读取外部媒体会话失败", e)
            updateControllers(emptyList())
        }
        publish()
    }

    fun stop() {
        started = false
        listener = null
        ExternalNotificationStore.removeListener(notificationLyricListener)
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
        } catch (e: Exception) {
            CrashLogManager.logException("SyncSessionTracker", "移除媒体会话监听失败", e)
        }
        unregisterControllerCallbacks()
        controllers = emptyList()
        activeController = null
        lastTrackKey = null
        lastCover = null
        sessionLyrics.clear()
        lyricResolver.clear()
    }

    fun togglePlayPause() {
        val controller = activeController ?: return
        val state = controller.playbackState?.state
        if (state == PlaybackState.STATE_PLAYING ||
            state == PlaybackState.STATE_BUFFERING ||
            state == PlaybackState.STATE_CONNECTING
        ) {
            controller.transportControls.pause()
        } else {
            controller.transportControls.play()
        }
        scheduleRefresh()
    }

    fun skipNext() {
        activeController?.transportControls?.skipToNext()
        scheduleRefresh()
    }

    fun skipPrevious() {
        activeController?.transportControls?.skipToPrevious()
        scheduleRefresh()
    }

    fun seekTo(positionMs: Long) {
        activeController?.transportControls?.seekTo(positionMs.coerceAtLeast(0L))
        scheduleRefresh()
    }

    fun pause() {
        activeController?.transportControls?.pause()
        scheduleRefresh()
    }

    fun play() {
        activeController?.transportControls?.play()
        scheduleRefresh()
    }

    private fun scheduleRefresh() {
        handler.postDelayed({ if (started) publish() }, COMMAND_REFRESH_DELAY_MS)
    }

    private fun updateControllers(list: List<MediaController>) {
        val external = list.filter { it.packageName != context.packageName }
        unregisterControllerCallbacks()
        val registered = HashMap<MediaController, MediaController.Callback>()
        external.forEach { controller ->
            val callback = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = publish()

                override fun onMetadataChanged(metadata: MediaMetadata?) = publish()

                override fun onSessionDestroyed() = publish()

                override fun onSessionEvent(event: String, extras: Bundle?) {
                    extractSessionEventLyric(event, extras)?.let { lyric ->
                        sessionLyrics[controller.packageName] = lyric
                    }
                    publish()
                }
            }
            try {
                controller.registerCallback(callback, handler)
                registered[controller] = callback
            } catch (e: Exception) {
                CrashLogManager.logException("SyncSessionTracker", "注册媒体会话回调失败", e)
            }
        }
        callbackControllers = registered
        controllers = external
    }

    private fun unregisterControllerCallbacks() {
        callbackControllers.forEach { (controller, callback) ->
            try {
                controller.unregisterCallback(callback)
            } catch (e: Exception) {
                // 会话已销毁时注销失败可忽略
                CrashLogManager.logException("SyncSessionTracker", "注销媒体会话回调失败", e)
            }
        }
        callbackControllers = emptyMap()
    }

    private fun extractSessionEventLyric(event: String, extras: Bundle?): String? {
        extractLyricLineFromBundle(extras)?.let { return it }
        if (!event.contains("lyric", ignoreCase = true) && !event.contains("歌词")) return null
        val keys = runCatching { extras?.keySet() }.getOrNull() ?: return null
        for (key in keys) {
            val value = runCatching { extras?.getCharSequence(key) }.getOrNull() ?: continue
            sanitizeExternalLyricLine(value.toString())?.let { return it }
        }
        return null
    }

    private fun currentSnapshot(): ExternalSessionSnapshot? = activeController?.let(::buildSnapshot)

    private fun publish() {
        if (!started) return
        val chosen = pickActiveController()
        activeController = chosen
        val snapshot = chosen?.let(::buildSnapshot)
        listener?.invoke(snapshot)
    }

    private fun pickActiveController(): MediaController? {
        val usable = controllers.mapNotNull { controller ->
            val state = controller.playbackState ?: return@mapNotNull null
            if (state.state == PlaybackState.STATE_NONE) return@mapNotNull null
            val metadata = controller.metadata ?: return@mapNotNull null
            if (metadataTitle(metadata).isBlank()) return@mapNotNull null
            controller to state
        }
        if (usable.isEmpty()) return null
        val playing = usable.filter {
            it.second.state == PlaybackState.STATE_PLAYING ||
                it.second.state == PlaybackState.STATE_BUFFERING
        }
        return (playing.ifEmpty { usable }).maxByOrNull { it.second.lastPositionUpdateTime }?.first
    }

    private fun buildSnapshot(controller: MediaController): ExternalSessionSnapshot? {
        val metadata = controller.metadata ?: return null
        val state = controller.playbackState ?: return null
        val rawTitle = metadataTitle(metadata)
        if (rawTitle.isBlank()) return null
        val rawArtist = metadataArtist(metadata)
        val album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        val mediaId = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty()
        val duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf { it > 0L } ?: 0L
        val metadataLyric = extractLyricLineFromBundle(metadata.description.extras)
            ?: extractLyricLineFromBundle(state.extras)
        val resolved = lyricResolver.resolve(
            RawExternalMetadata(
                packageName = controller.packageName,
                title = rawTitle,
                artist = rawArtist,
                album = album,
                mediaId = mediaId,
                durationMs = duration,
                extraLyric = metadataLyric,
            )
        )
        val title = resolved.title
        val artist = resolved.artist
        val trackKey = "${controller.packageName}|$mediaId|$title|$artist"
        if (trackKey != lastTrackKey) {
            // 切歌后不沿用上一首的会话事件歌词
            sessionLyrics.remove(controller.packageName)
        }
        val notificationInfo = notificationInfoFor(controller.packageName, title, artist)
        val lyricLine = resolved.lyricLine
            ?: sessionLyrics[controller.packageName]
            ?: notificationInfo?.lyric
        val cover = if (trackKey == lastTrackKey && lastCover != null) {
            lastCover
        } else {
            decodeCover(metadata) ?: notificationInfo?.cover
        }
        lastTrackKey = trackKey
        lastCover = cover
        val now = SystemClock.elapsedRealtime()
        val playing = state.state == PlaybackState.STATE_PLAYING ||
            state.state == PlaybackState.STATE_BUFFERING
        val advancing = state.state == PlaybackState.STATE_PLAYING
        val speed = if (advancing) state.playbackSpeed.takeIf { it > 0f } ?: 1f else 0f
        val updatedAt = if (advancing) {
            state.lastPositionUpdateTime.takeIf { it > 0L } ?: now
        } else {
            now
        }
        val actions = state.actions
        return ExternalSessionSnapshot(
            source = SyncSourceSnapshot(
                trackKey = trackKey,
                isPlaying = playing,
                basePositionMs = state.position.coerceAtLeast(0L),
                positionUpdatedAtMs = updatedAt,
                playbackSpeed = speed,
            ),
            packageName = controller.packageName,
            title = title,
            artist = artist,
            durationMs = duration,
            canSeek = (actions and PlaybackState.ACTION_SEEK_TO) != 0L && duration > 0L,
            canSkipNext = (actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L,
            canSkipPrevious = (actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L,
            canTogglePlay = state.state != PlaybackState.STATE_NONE,
            cover = cover,
            lyricLine = sanitizeExternalLyricLine(lyricLine)
                ?.takeIf { !it.equals(title, ignoreCase = true) && !it.equals(artist, ignoreCase = true) },
        )
    }

    private fun notificationInfoFor(
        packageName: String,
        title: String,
        artist: String,
    ): ExternalNotificationInfo? {
        val notification = ExternalNotificationStore.latest(packageName) ?: return null
        val notificationTitle = notification.songTitle
        if (!notificationTitle.isNullOrBlank()) {
            val titleMatches = title.contains(notificationTitle, ignoreCase = true) ||
                notificationTitle.contains(title, ignoreCase = true)
            val artistMatches = artist.isNotBlank() && (
                artist.contains(notificationTitle, ignoreCase = true) ||
                    notificationTitle.contains(artist, ignoreCase = true)
                )
            if (!titleMatches && !artistMatches) return null
        }
        return notification
    }

    private fun metadataTitle(metadata: MediaMetadata): String =
        metadata.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            ?: metadata.description.title?.toString()?.takeIf { it.isNotBlank() }
            ?: ""

    private fun metadataArtist(metadata: MediaMetadata): String =
        metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
            ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)?.takeIf { it.isNotBlank() }
            ?: metadata.getString(MediaMetadata.METADATA_KEY_AUTHOR)?.takeIf { it.isNotBlank() }
            ?: metadata.description.subtitle?.toString().orEmpty()

    private fun decodeCover(metadata: MediaMetadata): Bitmap? = runCatching {
        metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            ?: metadata.description.iconBitmap
    }.getOrNull()

    private companion object {
        const val COMMAND_REFRESH_DELAY_MS = 250L
    }
}