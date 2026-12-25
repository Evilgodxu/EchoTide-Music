package com.yichao.evilgodxu.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.media.session.MediaSession.Token
import androidx.core.graphics.createBitmap
import com.yichao.evilgodxu.MainActivity
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.feature.player.R as PlayerR
import com.yichao.evilgodxu.data.music.api.NeteaseMusicApi
import com.yichao.evilgodxu.data.music.metadata.LargeCoverStore
import com.yichao.evilgodxu.data.music.metadata.MusicCoverLoader
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.log.CrashLogManager
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 播放通知：平台 MediaStyle + 媒体会话 + 标准动作，封面来源与裁切方式由本类负责；
 * 封面按通知展示尺寸取图并居中裁成方形。
 */
internal class PlaybackNotification(
    private val service: Service,
    private val scope: CoroutineScope,
    private val sessionToken: () -> Token?,
) {

    companion object {
        const val NOTIFICATION_ID = 1001
        const val ACTION_TOGGLE = "com.yichao.evilgodxu.action.TOGGLE_PLAYBACK"
        const val ACTION_PREVIOUS = "com.yichao.evilgodxu.action.PREVIOUS_TRACK"
        const val ACTION_NEXT = "com.yichao.evilgodxu.action.NEXT_TRACK"
        const val ACTION_DISMISS = "com.yichao.evilgodxu.action.DISMISS_PLAYBACK"

        // 沿用既有渠道标识，保留用户对播放通知的静音等设置
        private const val CHANNEL_ID = "default_channel_id"
        // 通知大图标展示档位：与系统通知图标同尺，避免为大图解码和跨进程传输
        private const val COVER_SIZE_DP = 64
        private const val REQUEST_CONTENT = 0
        private const val REQUEST_PREVIOUS = 1
        private const val REQUEST_TOGGLE = 2
        private const val REQUEST_NEXT = 3
        private const val REQUEST_DISMISS = 4
    }

    private data class CoverKey(val audioUri: String, val revision: Int)

    private val notificationManager = service.getSystemService(NotificationManager::class.java)

    private var trackKey: CoverKey? = null
    private var coverBitmap: Bitmap? = null
    private var coverJob: Job? = null

    private var currentTrack: MusicTrack? = null
    private var playWhenReady = false
    private var isPlaying = false
    private var foreground = false
    private var positionMs = 0L
    private var inForeground = false

    val contentIntent: PendingIntent = PendingIntent.getActivity(
        service,
        REQUEST_CONTENT,
        Intent(service, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** 建通道：低重要度，不在状态栏响铃 */
    fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            service.getString(R.string.playback_notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    /** 刷新通知；track 为空时收掉通知与前台状态 */
    fun update(
        track: MusicTrack?,
        playWhenReady: Boolean,
        isPlaying: Boolean,
        foreground: Boolean,
        positionMs: Long,
        coverRevision: Int,
    ) {
        if (track == null) {
            clear()
            return
        }
        currentTrack = track
        this.playWhenReady = playWhenReady
        this.isPlaying = isPlaying
        this.foreground = foreground
        this.positionMs = positionMs
        requestCover(track, coverRevision)
        post()
    }

    /**
     * 进入前台并展示准备中占位通知。
     * 必须在服务创建后尽早调用：后台启动前台服务只有这一次窗口，之后重试 startForeground 会被系统拒绝。
     */
    fun enterForegroundPlaceholder() {
        showPreparing()
    }

    /** 准备阶段保持前台占位；已有前台身份时只更新通知，不再重复申请 */
    fun showPreparing() {
        val placeholder = Notification.Builder(service, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_transparent)
            .setBadgeIconType(Notification.BADGE_ICON_NONE)
            .setContentTitle(service.getString(R.string.app_name))
            .setContentText(service.getString(R.string.playback_notification_preparing))
            .setContentIntent(contentIntent)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
        if (inForeground) {
            notificationManager.notify(NOTIFICATION_ID, placeholder)
        } else {
            startForegroundGuarded(placeholder)
        }
    }

    /** 移除通知并退出前台 */
    fun clear() {
        currentTrack = null
        isPlaying = false
        coverJob?.cancel()
        coverJob = null
        trackKey = null
        coverBitmap = null
        inForeground = false
        service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        notificationManager.cancel(NOTIFICATION_ID)
    }

    // 按曲目与封面版本取图；同键只取一次，取回后刷新通知
    private fun requestCover(track: MusicTrack, revision: Int) {
        val key = CoverKey(track.audioUri, revision)
        if (key == trackKey) return
        trackKey = key
        coverBitmap = null
        val sizePx = coverSizePx()
        coverJob?.cancel()
        coverJob = scope.launch {
            val bitmap = loadCover(track, sizePx)
            val fitted = bitmap?.let { withContext(Dispatchers.Default) { fitSquare(it, sizePx) } }
            if (trackKey != key) return@launch
            coverBitmap = fitted
            post()
        }
    }

    private suspend fun loadCover(track: MusicTrack, sizePx: Int): Bitmap? {
        LargeCoverStore.peek(track.audioUri)?.let { return it }
        MusicCoverLoader.loadLarge(service, track, sizePx)?.let { return it }
        // 在线曲尚未落盘内嵌封面时按其封面地址取
        val url = track.neteaseCoverUrl
        if (url.isBlank()) return null
        return NeteaseMusicApi.loadCoverBytes(url)
            ?.let { bytes -> runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() }
    }

    private fun post() {
        val track = currentTrack ?: return
        val token = sessionToken() ?: return
        val notification = buildNotification(track, token)
        if (foreground) {
            if (!inForeground) {
                startForegroundGuarded(notification)
            } else {
                notificationManager.notify(NOTIFICATION_ID, notification)
            }
        } else {
            if (inForeground) {
                // 暂停后保留通知，但把进程降回普通调度组
                service.stopForeground(Service.STOP_FOREGROUND_DETACH)
                inForeground = false
            }
            notificationManager.notify(NOTIFICATION_ID, notification)
        }
    }

    /** 进入前台失败只记录并保底更新通知，不再尝试从服务内部重新拉起自己 */
    private fun startForegroundGuarded(notification: Notification) {
        try {
            service.startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
            inForeground = true
        } catch (e: Exception) {
            CrashLogManager.logException("PlaybackNotification", "播放通知进入前台失败", e)
            notificationManager.notify(NOTIFICATION_ID, notification)
        }
    }

    // 与 media3 默认通知同构：MediaStyle + 标准动作，封面按展示档位作为专辑封面
    private fun buildNotification(track: MusicTrack, token: Token): Notification {
        val builder = Notification.Builder(service, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_transparent)
            .setBadgeIconType(Notification.BADGE_ICON_NONE)
            .setContentTitle(track.title)
            .setContentText(track.artist)
            .setContentIntent(contentIntent)
            .setDeleteIntent(actionIntent(ACTION_DISMISS, REQUEST_DISMISS))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setShowWhen(isPlaying)
            .setWhen(if (isPlaying) System.currentTimeMillis() - positionMs else 0L)
            .setUsesChronometer(isPlaying)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(service, R.drawable.ic_notification_previous),
                    service.getString(PlayerR.string.home_player_previous),
                    actionIntent(ACTION_PREVIOUS, REQUEST_PREVIOUS),
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(
                        service,
                        if (playWhenReady) R.drawable.ic_notification_pause else R.drawable.ic_notification_play,
                    ),
                    service.getString(
                        if (playWhenReady) PlayerR.string.home_player_pause else PlayerR.string.home_player_play,
                    ),
                    actionIntent(ACTION_TOGGLE, REQUEST_TOGGLE),
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(service, R.drawable.ic_notification_next),
                    service.getString(PlayerR.string.home_player_next),
                    actionIntent(ACTION_NEXT, REQUEST_NEXT),
                ).build(),
            )
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(token)
                    .setShowActionsInCompactView(0, 1, 2),
            )
        coverBitmap?.let(builder::setLargeIcon)
        return builder.build()
    }

    private fun actionIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(service, MusicPlaybackService::class.java).setAction(action)
        return PendingIntent.getForegroundService(
            service,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun coverSizePx(): Int =
        (COVER_SIZE_DP * service.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

    // 与元数据编辑页封面一致的裁切方式：居中裁成方形
    private fun fitSquare(source: Bitmap, sizePx: Int): Bitmap {
        val software = if (source.config == Bitmap.Config.HARDWARE) {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: return createBitmap(sizePx, sizePx)
        } else {
            source
        }
        val side = min(software.width, software.height)
        val left = (software.width - side) / 2
        val top = (software.height - side) / 2
        val target = createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
        val canvas = Canvas(target)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(
            software,
            Rect(left, top, left + side, top + side),
            Rect(0, 0, sizePx, sizePx),
            paint,
        )
        return target
    }
}
