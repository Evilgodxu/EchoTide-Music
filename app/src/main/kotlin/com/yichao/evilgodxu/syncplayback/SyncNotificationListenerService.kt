package com.yichao.evilgodxu.syncplayback

import android.app.Notification
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

internal data class ExternalNotificationLyric(
    val packageName: String,
    val text: String,
    val songTitle: String?,
    val artist: String?,
    val updatedAtElapsedMs: Long,
)

// 通知监听服务与媒体会话追踪器之间共享的最新通知歌词
internal object ExternalNotificationLyricStore {
    private val latestByPackage = ConcurrentHashMap<String, ExternalNotificationLyric>()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun latest(packageName: String): ExternalNotificationLyric? = latestByPackage[packageName]

    fun update(value: ExternalNotificationLyric) {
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
 * 取得通知使用权后读取其他音乐应用媒体通知里的歌词信息。
 * 歌词只作为跟随态展示的补充；播放控制仍通过 MediaSession 转发。
 */
class SyncNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching { activeNotifications }.getOrNull()
            ?.forEach(::handleNotification)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        ExternalNotificationLyricStore.clearAll()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        handleNotification(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val packageName = sbn?.packageName ?: return
        if (packageName == this.packageName) return
        ExternalNotificationLyricStore.clearPackage(packageName)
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
        if (candidate != null) {
            ExternalNotificationLyricStore.update(
                ExternalNotificationLyric(
                    packageName = packageName,
                    text = candidate,
                    songTitle = title.ifBlank { null },
                    artist = null,
                    updatedAtElapsedMs = SystemClock.elapsedRealtime(),
                )
            )
            return
        }
        // 通知已切换到新歌但新通知里没有歌词时，清掉上一首残留
        val previous = ExternalNotificationLyricStore.latest(packageName) ?: return
        val previousTitle = previous.songTitle
        if (title.isNotBlank() && !previousTitle.isNullOrBlank() &&
            !title.contains(previousTitle, ignoreCase = true) &&
            !previousTitle.contains(title, ignoreCase = true)
        ) {
            ExternalNotificationLyricStore.clearPackage(packageName)
        }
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

    private fun validLyricCandidate(value: String?): String? {
        val text = value?.trim().orEmpty()
        if (text.isEmpty() || text.length > 160) return null
        if (text in CONTROL_TEXTS) return null
        return text
    }

    private companion object {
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