package com.yichao.evilgodxu.service

import android.app.Service
import android.app.PendingIntent
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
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

/**
 * 系统媒体会话：平台 MediaSession 直连系统媒体控件、蓝牙与媒体键。
 * 只在主线程创建、更新与释放；独占期间把音量通道切到远端，音量键与系统音量面板都落到自持音量。
 */
internal class PlaybackMediaSession(
    service: Service,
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

        // 上一首/下一首的媒体键直接走应用切歌，不落回平台默认的曲目跳转
        override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
            val keyEvent = mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            if (keyEvent?.action == KeyEvent.ACTION_DOWN) {
                when (keyEvent.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                    KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> {
                        this@PlaybackMediaSession.onSkipToPrevious()
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_NEXT,
                    KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> {
                        this@PlaybackMediaSession.onSkipToNext()
                        return true
                    }
                }
            }
            return super.onMediaButtonEvent(mediaButtonIntent)
        }
    }

    private val session: MediaSession = MediaSession(service, SESSION_TAG).apply {
        setSessionActivity(contentIntent)
        setCallback(callback, handler)
    }

    val token: MediaSession.Token get() = session.sessionToken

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