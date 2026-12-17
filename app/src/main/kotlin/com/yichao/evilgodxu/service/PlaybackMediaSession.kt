package com.yichao.evilgodxu.service

import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.yichao.evilgodxu.utils.ignoreFailure
import com.yichao.evilgodxu.data.music.playback.engine.EnginePlaybackState

/** 会话发布所需的一帧状态，由服务从引擎与当前曲目读取 */
internal data class PlaybackSessionSnapshot(
    val mediaId: String?,
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
    val positionMs: Long,
    val playbackState: EnginePlaybackState,
    val isPlaying: Boolean,
)

/** 平台会话的按键语义，不依赖播放器类型；真正的指令由服务执行。 */
internal enum class RemoteMediaKey {
    PLAY,
    PAUSE,
    STOP,
    TOGGLE,
    NEXT,
    PREVIOUS,
    SEEK_FORWARD,
    SEEK_BACKWARD,
    NONE,
}

internal fun remoteMediaKeyOf(keyCode: Int, action: Int, isPlaying: Boolean, repeatCount: Int = 0): RemoteMediaKey {
    if (action != KeyEvent.ACTION_DOWN || repeatCount > 0) return RemoteMediaKey.NONE
    return when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY -> RemoteMediaKey.PLAY
        KeyEvent.KEYCODE_MEDIA_PAUSE -> RemoteMediaKey.PAUSE
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK ->
            if (isPlaying) RemoteMediaKey.PAUSE else RemoteMediaKey.PLAY
        KeyEvent.KEYCODE_MEDIA_STOP -> RemoteMediaKey.STOP
        KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> RemoteMediaKey.NEXT
        KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> RemoteMediaKey.PREVIOUS
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> RemoteMediaKey.SEEK_FORWARD
        KeyEvent.KEYCODE_MEDIA_REWIND -> RemoteMediaKey.SEEK_BACKWARD
        else -> RemoteMediaKey.NONE
    }
}

@Suppress("DEPRECATION") // getParcelableExtra(String, Class) 的兼容路径对系统转发来的按键 Intent 不可用。
internal fun remoteMediaKeyIntentOf(mediaButtonIntent: Intent?, packageName: String? = null): KeyEvent? {
    if (mediaButtonIntent == null || mediaButtonIntent.action != Intent.ACTION_MEDIA_BUTTON) return null
    val component = mediaButtonIntent.component
    if (packageName != null) {
        if (component != null && component.packageName != packageName) return null
        // 平台派发来的广播 Intent 会被补上本包的应用上下文，不能把它当来源包写进会话。
        val targetPackage = mediaButtonIntent.`package`
        if (targetPackage != null && targetPackage != packageName) return null
    }
    return runCatching { mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT) as? KeyEvent }.getOrNull()
}

/**
 * 系统媒体会话：平台 MediaSession 直连系统媒体控件、蓝牙与媒体键。
 * 只在主线程创建、更新与释放；独占期间把音量通道切到远端，音量键与系统音量面板都落到自持音量。
 */
internal class PlaybackMediaSession(
    private val service: Service,
    contentIntent: PendingIntent,
    private val onPlay: () -> Unit,
    private val onPause: () -> Unit,
    private val onStop: () -> Unit,
    private val onSeekTo: (Long) -> Unit,
    private val onSkipToNext: () -> Unit,
    private val onSkipToPrevious: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())

    private val callback = object : MediaSession.Callback() {
        override fun onPlay() {
            this@PlaybackMediaSession.onPlay()
        }

        override fun onPause() {
            this@PlaybackMediaSession.onPause()
        }

        override fun onStop() {
            this@PlaybackMediaSession.onStop()
        }

        override fun onSeekTo(pos: Long) {
            this@PlaybackMediaSession.onSeekTo(pos)
        }

        override fun onSkipToNext() {
            this@PlaybackMediaSession.onSkipToNext()
        }

        override fun onSkipToPrevious() {
            this@PlaybackMediaSession.onSkipToPrevious()
        }

        override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
            val keyEvent = remoteMediaKeyIntentOf(mediaButtonIntent, service.packageName) ?: return false
            return handleRemoteMediaKey(keyEvent)
        }

    }

    private val session: MediaSession = MediaSession(service, SESSION_TAG).apply {
        setSessionActivity(contentIntent)
        setCallback(callback, handler)
        isActive = true
    }

    val token: MediaSession.Token get() = session.sessionToken
    private var snapshot: PlaybackSessionSnapshot? = null
    private var buttonPlayerIntent: PendingIntent? = null
    private var receiverRegistered = false
    private val buttonReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val event = remoteMediaKeyIntentOf(intent, service.packageName) ?: return
            if (context?.packageName == service.packageName) handleRemoteMediaKey(event)
        }
    }

    /** 播放通知的媒体键与系统派发的媒体键走同一入口，可切歌而不只停在当前曲目。 */
    fun start() {
        val component = ComponentName(service, MusicPlaybackService::class.java)
        buttonPlayerIntent = PendingIntent.getForegroundService(
            service, 0, Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(component),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val filter = IntentFilter(Intent.ACTION_MEDIA_BUTTON).apply { addCategory(Intent.CATEGORY_DEFAULT) }
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(service, buttonReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
        refreshActive()
    }

    fun receiveRemoteKey(intent: Intent) {
        val key = remoteMediaKeyIntentOf(intent, service.packageName) ?: return
        if (intent.component?.packageName != service.packageName) return
        handleRemoteMediaKey(key)
    }

    private fun handleRemoteMediaKey(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val key = remoteMediaKeyOf(event.keyCode, event.action, snapshot?.isPlaying ?: false, event.repeatCount)
        return when (key) {
            RemoteMediaKey.PLAY -> { onPlay(); true }
            RemoteMediaKey.PAUSE -> { onPause(); true }
            RemoteMediaKey.STOP -> { onStop(); true }
            RemoteMediaKey.TOGGLE -> { if (snapshot?.playbackState == EnginePlaybackState.BUFFERING) onPause() else onPlay(); true }
            RemoteMediaKey.NEXT -> { onSkipToNext(); true }
            RemoteMediaKey.PREVIOUS -> { onSkipToPrevious(); true }
            RemoteMediaKey.SEEK_FORWARD -> { onSeekTo((snapshot?.positionMs ?: 0L) + 10_000L); true }
            RemoteMediaKey.SEEK_BACKWARD -> { onSeekTo(((snapshot?.positionMs ?: 0L) - 10_000L).coerceAtLeast(0L)); true }
            RemoteMediaKey.NONE -> false
        }
    }

    private fun refreshActive() {
        val current = snapshot
        session.isActive = current !== null && (current.mediaId != null || current.title != null)
    }

    private data class MetadataKey(
        val mediaId: String?,
        val title: String?,
        val artist: String?,
        val album: String?,
        val durationMs: Long?,
    )

    private var publishedMetadataKey: MetadataKey? = null
    private var remoteVolume = false
    private var volumeProvider: VolumeProvider? = null
    private var onRemoteSetVolume: ((Int) -> Unit)? = null
    private var onRemoteAdjustVolume: ((Int) -> Unit)? = null

    /** 发布一帧播放状态；元数据只在字段变化时重发 */
    fun publish(snapshot: PlaybackSessionSnapshot) {
        this.snapshot = snapshot
        refreshActive()
        publishMetadata(snapshot)
        val stateCode = when (sessionPlaybackStateOf(snapshot.playbackState, snapshot.isPlaying)) {
            SessionPlaybackState.NONE -> PlaybackState.STATE_NONE
            SessionPlaybackState.BUFFERING -> PlaybackState.STATE_BUFFERING
            SessionPlaybackState.PAUSED -> PlaybackState.STATE_PAUSED
            SessionPlaybackState.PLAYING -> PlaybackState.STATE_PLAYING
        }
        val positionMs = snapshot.positionMs.coerceAtLeast(0L)
        val playbackState = PlaybackState.Builder()
            .setActions(SESSION_ACTIONS)
            .setState(
                stateCode,
                positionMs,
                if (stateCode == PlaybackState.STATE_PLAYING) 1f else 0f,
                SystemClock.elapsedRealtime(),
            )
            .setBufferedPosition(positionMs)
            .build()
        session.setPlaybackState(playbackState)
    }

    /** 独占接管后音量键与系统音量面板交由应用自持音量 */
    fun useRemoteVolume(
        maxStep: Int,
        currentStep: Int,
        onSetVolume: (Int) -> Unit,
        onAdjustVolume: (Int) -> Unit,
    ) {
        remoteVolume = true
        onRemoteSetVolume = onSetVolume
        onRemoteAdjustVolume = onAdjustVolume
        installRemoteVolume(maxStep, currentStep)
    }

    /** 归还设备后音量交回系统媒体流 */
    fun useLocalVolume() {
        if (!remoteVolume && volumeProvider == null) return
        remoteVolume = false
        volumeProvider = null
        session.setPlaybackToLocal(PLAYBACK_AUDIO_ATTRIBUTES)
    }

    /** 档位或可用区间变化后同步给系统；上限变化须重建远端通道 */
    fun updateRemoteVolume(maxStep: Int, currentStep: Int) {
        if (!remoteVolume) return
        val provider = volumeProvider
        if (provider == null || provider.maxVolume != maxStep) {
            installRemoteVolume(maxStep, currentStep)
        } else if (provider.currentVolume != currentStep) {
            provider.setCurrentVolume(currentStep)
        }
    }

    fun release() {
        if (receiverRegistered) {
            ignoreFailure { service.unregisterReceiver(buttonReceiver) }
            receiverRegistered = false
        }
        // 服务被回收后由媒体键按包内组件启动，而不是寻址由其他进程承载的会话。
        buttonPlayerIntent = null
        session.isActive = false
        handler.removeCallbacksAndMessages(null)
        volumeProvider = null
        onRemoteSetVolume = null
        onRemoteAdjustVolume = null
        session.release()
    }

    private fun installRemoteVolume(maxStep: Int, currentStep: Int) {
        val max = maxStep.coerceAtLeast(0)
        val provider = object : VolumeProvider(
            VolumeProvider.VOLUME_CONTROL_ABSOLUTE,
            max,
            currentStep.coerceIn(0, max),
        ) {
            override fun onSetVolumeTo(volume: Int) {
                onRemoteSetVolume?.invoke(volume)
            }

            override fun onAdjustVolume(direction: Int) {
                onRemoteAdjustVolume?.invoke(direction)
            }
        }
        volumeProvider = provider
        session.setPlaybackToRemote(provider)
    }

    private fun publishMetadata(snapshot: PlaybackSessionSnapshot) {
        val key = MetadataKey(
            mediaId = snapshot.mediaId,
            title = snapshot.title,
            artist = snapshot.artist,
            album = snapshot.album,
            durationMs = snapshot.durationMs,
        )
        if (key == publishedMetadataKey) return
        publishedMetadataKey = key
        if (snapshot.mediaId == null && snapshot.title == null) {
            session.setMetadata(null)
            return
        }
        val builder = MediaMetadata.Builder()
        snapshot.mediaId?.let { builder.putString(MediaMetadata.METADATA_KEY_MEDIA_ID, it) }
        snapshot.title?.let { builder.putString(MediaMetadata.METADATA_KEY_TITLE, it) }
        snapshot.artist?.let { builder.putString(MediaMetadata.METADATA_KEY_ARTIST, it) }
        snapshot.album?.let { builder.putString(MediaMetadata.METADATA_KEY_ALBUM, it) }
        snapshot.durationMs?.takeIf { it > 0L }
            ?.let { builder.putLong(MediaMetadata.METADATA_KEY_DURATION, it) }
        session.setMetadata(builder.build())
    }

    private companion object {
        const val SESSION_TAG = "YiChaoMusicPlayback"

        val PLAYBACK_AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        /** 起播/暂停、停止、当前项内定位与上一首/下一首 */
        val SESSION_ACTIONS: Long =
            PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SEEK_TO or
                PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS
    }
}