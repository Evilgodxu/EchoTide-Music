package com.yichao.evilgodxu.syncplayback

import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.graphics.createBitmap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

internal data class ExternalNotificationInfo(
    val packageName: String,
    val lyric: String?,
    val songTitle: String?,
    val cover: Bitmap?,
    val updatedAtElapsedMs: Long,
)

// 通知监听服务与媒体会话追踪器之间共享的媒体通知信息（歌词、封面兜底）
internal object ExternalNotificationStore {
    private val latestByPackage = ConcurrentHashMap<String, ExternalNotificationInfo>()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun latest(packageName: String): ExternalNotificationInfo? = latestByPackage[packageName]

    fun update(value: ExternalNotificationInfo) {
        latestByPackage[value.packageName] = value
        notifyListeners()
    }

    fun clearPackage(packageName: String) {
        if (latestByPackage.remove(packageName) != null) notifyListeners()
    }

    fun clearAll() {
        if (latestByPackage.isEmpty()) return
        latestByPackage.clear()
        notifyListeners()
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        listeners.forEach { listener ->
            try {
                listener()
            } catch (_: Exception) {
                // 单个监听者失败不影响其他观察者
            }
        }
    }
}

/**
 * 取得通知使用权后读取其他音乐应用媒体通知里的歌词与封面兜底信息。
 * 播放控制仍通过 MediaSession 转发。
 */
class SyncNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching { activeNotifications }.getOrNull()
            ?.forEach(::handleNotification)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        ExternalNotificationStore.clearAll()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        handleNotification(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val packageName = sbn?.packageName ?: return
        if (packageName == this.packageName) return
        ExternalNotificationStore.clearPackage(packageName)
    }

    private fun handleNotification(sbn: StatusBarNotification?) {
        val packageName = sbn?.packageName ?: return
        if (packageName == this.packageName) return
        val notification = sbn.notification ?: return
        val extras = notification.extras ?: Bundle()
        if (!isMediaNotification(notification, extras, packageName)) return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val candidate = extractLyricFromNotification(notification, extras, title, text)
        val previous = ExternalNotificationStore.latest(packageName)
        val sameTrack = previous?.songTitle != null &&
            title.isNotBlank() &&
            (title.contains(previous.songTitle, ignoreCase = true) ||
                previous.songTitle.contains(title, ignoreCase = true))
        val normalizedTitle = title.ifBlank { null }
        if (candidate == null && normalizedTitle != null && !sameTrack) {
            // 通知已经切到新歌：上一首残留的歌词与封面不能继续沿用
            ExternalNotificationStore.clearPackage(packageName)
        }
        val lyric = candidate ?: previous?.lyric?.takeIf { sameTrack }
        val cover = notificationCover(notification, extras) ?: previous?.cover?.takeIf { sameTrack }
        if (normalizedTitle == null && lyric == null && cover == null) return
        ExternalNotificationStore.update(
            ExternalNotificationInfo(
                packageName = packageName,
                lyric = lyric,
                songTitle = normalizedTitle,
                cover = cover,
                updatedAtElapsedMs = SystemClock.elapsedRealtime(),
            )
        )
    }

    private fun isMediaNotification(notification: Notification, extras: Bundle, packageName: String): Boolean {
        if (packageName in MUSIC_APP_PACKAGES) return true
        if (notification.category == Notification.CATEGORY_TRANSPORT) return true
        if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return true
        val template = runCatching { extras.getString("android.template") }.getOrNull().orEmpty()
        return template.contains("MediaStyle")
    }

    private fun extractLyricFromNotification(
        notification: Notification,
        extras: Bundle,
        title: String,
        text: String,
    ): String? {
        extractLyricLineFromBundle(extras)?.let(::validLyricCandidate)?.let { return it }
        val ticker = notification.tickerText?.toString()?.trim().orEmpty()
        if (ticker.isNotBlank() &&
            (title.isBlank() || (
                !ticker.equals(title, ignoreCase = true) &&
                    !ticker.contains(title, ignoreCase = true)
                ))
        ) {
            sanitizeExternalLyricLine(ticker)?.let(::validLyricCandidate)?.let { return it }
        }
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        if (subText.isNotBlank() &&
            !subText.equals(title, ignoreCase = true) &&
            !subText.equals(text, ignoreCase = true)
        ) {
            sanitizeExternalLyricLine(subText)?.let(::validLyricCandidate)?.let { return it }
        }
        return null
    }

    private fun notificationCover(notification: Notification, extras: Bundle): Bitmap? {
        val icon = notification.getLargeIcon() ?: runCatching {
            extras.getParcelable(EXTRA_LARGE_ICON_KEY, Icon::class.java)
        }.getOrNull()
        if (icon != null) {
            val drawable = runCatching { icon.loadDrawable(this) }.getOrNull()
            drawableToBitmap(drawable)?.let { return it }
        }
        return null
    }

    private fun drawableToBitmap(drawable: Drawable?): Bitmap? {
        if (drawable == null) return null
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: DEFAULT_ICON_SIZE
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: DEFAULT_ICON_SIZE
        if (width <= 0 || height <= 0) return null
        return runCatching {
            val bitmap = createBitmap(width, height)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, width, height)
            drawable.draw(canvas)
            bitmap
        }.getOrNull()
    }

    private fun validLyricCandidate(value: String?): String? {
        val text = value?.trim().orEmpty()
        if (text.isEmpty() || text.length > 160) return null
        if (text in CONTROL_TEXTS) return null
        return text
    }

    private companion object {
        const val DEFAULT_ICON_SIZE = 128
        const val EXTRA_LARGE_ICON_KEY = "android.largeIcon"

        val MUSIC_APP_PACKAGES = setOf(
            "com.tencent.qqmusic",
            "com.netease.cloudmusic",
            "com.netease.cloudmusic.lite",
            "com.kugou.android",
            "com.kugou.android.lite",
            "cn.kuwo.player",
            "com.miui.player",
            "com.luna.music",
            "com.apple.android.music",
        )

        val CONTROL_TEXTS = setOf(
            "播放", "暂停", "上一首", "下一首", "播放中", "已暂停", "未知歌曲",
        )
    }
}